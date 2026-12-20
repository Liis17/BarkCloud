using System.Net;
using System.Security.Claims;
using System.Text.Encodings.Web;
using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.Album.ListFileAlbumMemberships;
using BarkCloud.Files.Host;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Shared.Identity;
using Google.Protobuf;
using Grpc.Core;
using Grpc.Net.Client;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Hosting.Server;
using Microsoft.AspNetCore.Hosting.Server.Features;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using FilesRpc = global::BarkCloud.Proto.Files;

namespace BarkCloud.Files.Tests.Host;

public sealed class AlbumMembershipGrpcTests
{
    [Fact]
    public async Task ProtobufClientInvokesUserScopedRpcOverLoopbackHttp2()
    {
        using var fixture = new SqliteFilesContext();
        var db = fixture.Context;
        var file = Guid.NewGuid(); var album = Guid.NewGuid(); var now = DateTime.UtcNow;
        db.UploadedFiles.Add(new UploadFile { Id = file, CreatedAt = now, UploadedAt = now, Etag = "test",
            Uploaders = [131], Type = UploadFileType.CloudFile, MediaKind = MediaKind.Photo });
        db.Albums.Add(new Domain.Album { Id = album, Name = "fixture", OwnerId = 131, CreatedAt = now, UpdatedAt = now });
        db.AlbumItems.Add(new AlbumItem { Id = Guid.NewGuid(), FileId = file, AlbumId = album, OwnerId = 131, AddedAt = now });
        await db.SaveChangesAsync();

        var builder = WebApplication.CreateBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(o => o.Listen(IPAddress.Loopback, 0, l => l.Protocols = HttpProtocols.Http2));
        builder.Services.AddGrpc();
        builder.Services.AddAuthentication("fixture").AddScheme<AuthenticationSchemeOptions, FixtureIdentity>("fixture", _ => {});
        builder.Services.AddAuthorization(o => o.AddPolicy(nameof(TokenType.User), p =>
            p.RequireAuthenticatedUser().RequireClaim(IdentityClaims.TokenType, nameof(TokenType.User))));
        builder.Services.AddHttpContextAccessor();
        builder.Services.AddScoped<UserContext>();
        builder.Services.AddSingleton(db);
        builder.Services.AddScoped<IAlbumStorage,AlbumStorage>();
        builder.Services.AddMediatR(c => c.RegisterServicesFromAssemblyContaining<ListFileAlbumMembershipsHandler>());
        await using var app = builder.Build();
        app.UseAuthentication(); app.UseAuthorization(); app.MapGrpcService<AlbumApiService>();
        await app.StartAsync();
        var url = app.Services.GetRequiredService<IServer>().Features.Get<IServerAddressesFeature>()!.Addresses.Single();
        using var channel = GrpcChannel.ForAddress(url, new GrpcChannelOptions { HttpHandler = new SocketsHttpHandler { UseProxy = false } });
        var client = channel.CreateCallInvoker();
        // Files compiles the server half of the shared contract. Use the Android client's public wire path.
        var method = new Method<FilesRpc.ListFileAlbumMembershipsRequest, FilesRpc.ListFileAlbumMembershipsResponse>(
            MethodType.Unary, FilesRpc.AlbumApi.Descriptor.FullName, "ListFileAlbumMemberships",
            Marshallers.Create<FilesRpc.ListFileAlbumMembershipsRequest>(m => m.ToByteArray(), b => FilesRpc.ListFileAlbumMembershipsRequest.Parser.ParseFrom(b)),
            Marshallers.Create<FilesRpc.ListFileAlbumMembershipsResponse>(m => m.ToByteArray(), b => FilesRpc.ListFileAlbumMembershipsResponse.Parser.ParseFrom(b)));
        var request = new FilesRpc.ListFileAlbumMembershipsRequest { FileIds = { file.ToString() } };
        Task<FilesRpc.ListFileAlbumMembershipsResponse> Query(string? actor) =>
            client.AsyncUnaryCall(method, null, new CallOptions(headers: actor == null ? null : new Metadata { { "x-fixture-actor", actor } }), request).ResponseAsync;
        Assert.Equal(album.ToString(), Assert.Single((await Query("owner")).Memberships).AlbumId);
        Assert.Empty((await Query("other")).Memberships);
        Assert.Equal(StatusCode.Unauthenticated, (await Assert.ThrowsAsync<RpcException>(()=>Query(null))).StatusCode);
        Assert.Equal(StatusCode.PermissionDenied, (await Assert.ThrowsAsync<RpcException>(()=>Query("service"))).StatusCode);
        await app.StopAsync();
    }

    private sealed class FixtureIdentity(IOptionsMonitor<AuthenticationSchemeOptions> options, ILoggerFactory log, UrlEncoder encoder)
        : AuthenticationHandler<AuthenticationSchemeOptions>(options, log, encoder)
    {
        protected override Task<AuthenticateResult> HandleAuthenticateAsync()
        {
            var actor = Request.Headers["x-fixture-actor"].ToString();
            if (actor is not ("owner" or "other" or "service")) return Task.FromResult(AuthenticateResult.NoResult());
            var identity = new ClaimsIdentity([
                new Claim(IdentityClaims.UserId, actor == "other" ? "239" : "131"),
                new Claim(IdentityClaims.TokenType, actor == "service" ? nameof(TokenType.Service) : nameof(TokenType.User))
            ], Scheme.Name);
            return Task.FromResult(AuthenticateResult.Success(new AuthenticationTicket(new ClaimsPrincipal(identity), Scheme.Name)));
        }
    }
}
