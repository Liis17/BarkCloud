using BarkCloud.GrpcServer.Metrics;
using BarkCloud.Proto.Files;
using BarkCloud.Shared.Queue.Users;
using BarkCloud.Users.Domain;
using BarkCloud.Users.Features.ChangeBio;
using BarkCloud.Users.Features.ChangeName;
using BarkCloud.Users.Features.ChangeUsername;
using BarkCloud.Users.Features.SetProfilePicture;
using BarkCloud.Users.Features.SetProfilePictureServer;
using BarkCloud.Users.Infrastructure;
using BarkCloud.Users.Persistence.Contexts;
using BarkCloud.Users.Persistence.Services;
using BarkCloud.Users.Services;

using MassTransit;
using MassTransit.EntityFrameworkCoreIntegration;

using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging.Abstractions;

using Moq;

namespace BarkCloud.Users.IntegrationTests;

public class ProfileMutationOutboxTests
{
    [Theory]
    [InlineData("name")]
    [InlineData("username")]
    [InlineData("bio")]
    [InlineData("avatar")]
    [InlineData("server-avatar")]
    public async Task ProfileMutation_OutboxInsertFails_RollsBackProfile(string mutation)
    {
        await using var fixture = await SqliteOutboxFixture.CreateAsync();
        long userId;
        using (var scope = fixture.Services.CreateScope())
        {
            var context = scope.ServiceProvider.GetRequiredService<UsersContext>();
            var storage = scope.ServiceProvider.GetRequiredService<IUsersStorage>();
            userId = (await storage.CreateUser("alice", "Alice", "Smith", "alice@example.test")).Id;
            await context.Database.ExecuteSqlRawAsync("""
                CREATE TRIGGER reject_outbox BEFORE INSERT ON OutboxMessage
                BEGIN SELECT RAISE(FAIL, 'outbox write failed'); END;
                """);

            await FluentActions.Awaiting(() => ExecuteMutationAsync(mutation, scope.ServiceProvider, userId))
                .Should().ThrowAsync<DbUpdateException>();
        }

        await using var reader = fixture.CreateContext();
        AssertOriginal(await new UsersStorage(reader).GetById(userId));
        (await reader.Set<OutboxMessage>().AnyAsync()).Should().BeFalse();
    }

    [Theory]
    [InlineData("name")]
    [InlineData("username")]
    [InlineData("bio")]
    [InlineData("avatar")]
    [InlineData("server-avatar")]
    public async Task ProfileMutation_SavesProfileAndOutboxEvent(string mutation)
    {
        await using var fixture = await SqliteOutboxFixture.CreateAsync();
        long userId;
        using (var scope = fixture.Services.CreateScope())
        {
            var storage = scope.ServiceProvider.GetRequiredService<IUsersStorage>();
            userId = (await storage.CreateUser("alice", "Alice", "Smith", "alice@example.test")).Id;
            await ExecuteMutationAsync(mutation, scope.ServiceProvider, userId);
        }

        await using var reader = fixture.CreateContext();
        AssertUpdated(await new UsersStorage(reader).GetById(userId), mutation);
        (await reader.Set<OutboxMessage>().CountAsync()).Should().Be(1);
    }

    private static async Task ExecuteMutationAsync(string mutation, IServiceProvider services, long userId)
    {
        var context = services.GetRequiredService<UsersContext>();
        var storage = services.GetRequiredService<IUsersStorage>();
        var sender = services.GetRequiredService<UserInfoQueueSender>();
        var userContext = DeleteAccountTests.CreateUserContext(userId);

        switch (mutation)
        {
            case "name":
                await new ChangeNameCommandHandler(userContext, storage, sender,
                    NullLogger<ChangeNameCommandHandler>.Instance, context)
                    .Handle(new ChangeNameCommand { FirstName = "  New  ", LastName = "  Name  " }, default);
                break;
            case "username":
                await new ChangeUsernameCommandHandler(userContext, storage,
                    new ReservedUsernamesService(new ConfigurationBuilder().Build()), sender,
                    NullLogger<ChangeUsernameCommandHandler>.Instance, context)
                    .Handle(new ChangeUsernameCommand { Username = "  bob  " }, default);
                break;
            case "bio":
                await new ChangeBioCommandHandler(userContext, storage, sender,
                    NullLogger<ChangeBioCommandHandler>.Instance, context)
                    .Handle(new ChangeBioCommand { Bio = "new bio" }, default);
                break;
            case "avatar":
                await new SetProfilePictureCommandHandler(Mock.Of<FilesServerApi.FilesServerApiClient>(), storage,
                    userContext, sender, services.GetRequiredService<MetricsCollector>(),
                    NullLogger<SetProfilePictureCommandHandler>.Instance, context)
                    .Handle(new SetProfilePictureCommand { FileId = null }, default);
                break;
            case "server-avatar":
                await new SetProfilePictureServerCommandHandler(storage, sender,
                    NullLogger<SetProfilePictureServerCommandHandler>.Instance, context)
                    .Handle(new SetProfilePictureServerCommand
                    {
                        UserId = userId,
                        ProfilePictureUrl = "avatar.png",
                        ProfilePicturePreviewUrl = "preview.png"
                    }, default);
                break;
            default:
                throw new ArgumentOutOfRangeException(nameof(mutation), mutation, "Unknown profile mutation");
        }
    }

    private static void AssertOriginal(User? user)
    {
        user.Should().NotBeNull();
        user!.Username.Should().Be("alice");
        user.FirstName.Should().Be("Alice");
        user.LastName.Should().Be("Smith");
        user.Bio.Should().BeNull();
        user.ProfilePicture.Should().BeNull();
        user.ProfilePicturePreviewUrl.Should().BeNull();
    }

    private static void AssertUpdated(User? user, string mutation)
    {
        user.Should().NotBeNull();
        switch (mutation)
        {
            case "name":
                user!.FirstName.Should().Be("New");
                user.LastName.Should().Be("Name");
                break;
            case "username":
                user!.Username.Should().Be("bob");
                break;
            case "bio":
                user!.Bio.Should().Be("new bio");
                break;
            case "avatar":
                user!.ProfilePicture.Should().BeEmpty();
                user.ProfilePicturePreviewUrl.Should().BeEmpty();
                break;
            case "server-avatar":
                user!.ProfilePicture.Should().Be("avatar.png");
                user.ProfilePicturePreviewUrl.Should().Be("preview.png");
                break;
            default:
                throw new ArgumentOutOfRangeException(nameof(mutation), mutation, "Unknown profile mutation");
        }
    }

    private sealed class SqliteOutboxFixture : IAsyncDisposable
    {
        private readonly SqliteConnection _connection;
        private readonly IBusControl _bus;

        private SqliteOutboxFixture(SqliteConnection connection, ServiceProvider services, IBusControl bus)
        {
            _connection = connection;
            Services = services;
            _bus = bus;
        }

        public ServiceProvider Services { get; }

        public UsersContext CreateContext() => new(
            new DbContextOptionsBuilder<UsersContext>().UseSqlite(_connection).Options);

        public static async Task<SqliteOutboxFixture> CreateAsync()
        {
            var connection = new SqliteConnection("Data Source=:memory:");
            await connection.OpenAsync();

            var services = new ServiceCollection();
            services.AddLogging();
            services.AddSingleton<MetricsCollector>();
            services.AddDbContext<UsersContext>(options => options.UseSqlite(connection));
            services.AddTransient<IUsersStorage, UsersStorage>();
            services.AddScoped<UserInfoQueueSender>();
            services.AddMassTransit(registration =>
            {
                registration.AddEntityFrameworkOutbox<UsersContext>(options =>
                {
                    options.UseSqlite();
                    options.UseBusOutbox(busOutbox => busOutbox.DisableDeliveryService());
                });
                registration.UsingInMemory();
            });

            var provider = services.BuildServiceProvider();
            var bus = provider.GetRequiredService<IBusControl>();
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(10));
            await bus.StartAsync(timeout.Token);

            await using var context = provider.GetRequiredService<UsersContext>();
            await context.Database.EnsureCreatedAsync();
            return new SqliteOutboxFixture(connection, provider, bus);
        }

        public async ValueTask DisposeAsync()
        {
            try { await _bus.StopAsync(TimeSpan.FromSeconds(5)); }
            finally
            {
                await Services.DisposeAsync();
                await _connection.DisposeAsync();
            }
        }
    }
}
