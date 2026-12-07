using System.Data.Common;

using BarkCloud.Identity.Domain;
using BarkCloud.Identity.Persistence.Services;

using FluentAssertions;

using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

using Npgsql;

namespace BarkCloud.Identity.IntegrationTests;

public sealed class AuthPropertiesStorageUniqueUserIdTests
{
    [Fact]
    public async Task SetPendingOtpSecret_ConcurrentFirstCalls_CreateOneRow()
    {
        await using var database = await PostgresIdentityDatabase.CreateAsync();
        var barrier = new TwoReaderBarrierInterceptor();

        async Task SetSecret(string secret)
        {
            await using var context = database.CreateContext(barrier);
            await new AuthPropertiesStorage(context).SetPendingOtpSecret(
                42, secret, DateTime.UtcNow.AddMinutes(10));
        }

        await Task.WhenAll(SetSecret("FIRST"), SetSecret("SECOND"));

        await using var reader = database.CreateContext();
        (await reader.AuthUserProperties.CountAsync(x => x.UserId == 42)).Should().Be(1);
    }

    [Fact]
    public async Task TryReserveReauthPasswordAttempt_ConcurrentFirstCalls_ReservesBothAttemptsOnOneRow()
    {
        await using var database = await PostgresIdentityDatabase.CreateAsync();
        var barrier = new TwoReaderBarrierInterceptor();

        async Task<bool> Reserve()
        {
            await using var context = database.CreateContext(barrier);
            return await new AuthPropertiesStorage(context).TryReserveReauthPasswordAttempt(42);
        }

        (await Task.WhenAll(Reserve(), Reserve())).Should().OnlyContain(x => x);

        await using var reader = database.CreateContext();
        (await reader.AuthUserProperties.CountAsync(x => x.UserId == 42)).Should().Be(1);
        (await reader.AuthUserProperties.SingleAsync(x => x.UserId == 42)).ReauthPasswordAttempts.Should().Be(2);
    }

    [Fact]
    public async Task TryIssueEmailAuthCode_ConcurrentFirstCalls_IssuesOneCodeForOneRow()
    {
        await using var database = await PostgresIdentityDatabase.CreateAsync();
        var barrier = new TwoReaderBarrierInterceptor();
        var requestId = Guid.NewGuid();

        async Task<EmailAuthCodeIssueResult> Issue(string code)
        {
            await using var context = database.CreateContext(barrier);
            await using var transaction = await context.Database.BeginTransactionAsync();
            var result = await new AuthPropertiesStorage(context).TryIssueEmailAuthCodeWithSnapshot(
                42, EmailAuthCodePurpose.Reauthentication, code, requestId: requestId);
            await transaction.CommitAsync();
            return result;
        }

        (await Task.WhenAll(Issue("111111"), Issue("222222")))
            .Count(x => x.Sent).Should().Be(1);

        await using var reader = database.CreateContext();
        (await reader.AuthUserProperties.CountAsync(x => x.UserId == 42)).Should().Be(1);
    }

    [Fact]
    public async Task GetOrCreateUserHandle_ConcurrentFirstCalls_ReturnOneHandleFromOneRow()
    {
        await using var database = await PostgresIdentityDatabase.CreateAsync();
        var barrier = new TwoReaderBarrierInterceptor();

        async Task<byte[]> GetHandle()
        {
            await using var context = database.CreateContext(barrier);
            await using var transaction = await context.Database.BeginTransactionAsync();
            var userHandle = await new WebAuthnStorage(context).GetOrCreateUserHandle(42);
            await transaction.CommitAsync();
            return userHandle;
        }

        var handles = await Task.WhenAll(GetHandle(), GetHandle());

        handles[0].Should().Equal(handles[1]);
        await using var reader = database.CreateContext();
        (await reader.AuthUserProperties.CountAsync(x => x.UserId == 42)).Should().Be(1);
        (await reader.AuthUserProperties.SingleAsync(x => x.UserId == 42)).WebAuthnUserHandle
            .Should().Equal(handles[0]);
    }

    [Fact]
    public async Task DifferentFirstWrites_KeepAllSecurityStateOnOneRow()
    {
        await using var database = await PostgresIdentityDatabase.CreateAsync();
        var barrier = new TwoReaderBarrierInterceptor(4);
        var requestId = Guid.NewGuid();

        async Task SetPendingSecret()
        {
            await using var context = database.CreateContext(barrier);
            await new AuthPropertiesStorage(context).SetPendingOtpSecret(
                42, "PENDING-SECRET", DateTime.UtcNow.AddMinutes(10));
        }

        async Task<bool> ReserveReauthAttempt()
        {
            await using var context = database.CreateContext(barrier);
            return await new AuthPropertiesStorage(context).TryReserveReauthPasswordAttempt(42);
        }

        async Task<EmailAuthCodeIssueResult> IssueEmailCode()
        {
            await using var context = database.CreateContext(barrier);
            await using var transaction = await context.Database.BeginTransactionAsync();
            var result = await new AuthPropertiesStorage(context).TryIssueEmailAuthCodeWithSnapshot(
                42, EmailAuthCodePurpose.Reauthentication, "123456", requestId: requestId);
            await transaction.CommitAsync();
            return result;
        }

        async Task<byte[]> GetUserHandle()
        {
            await using var context = database.CreateContext(barrier);
            await using var transaction = await context.Database.BeginTransactionAsync();
            var userHandle = await new WebAuthnStorage(context).GetOrCreateUserHandle(42);
            await transaction.CommitAsync();
            return userHandle;
        }

        var pendingWrite = SetPendingSecret();
        var reauthWrite = ReserveReauthAttempt();
        var emailWrite = IssueEmailCode();
        var webAuthnWrite = GetUserHandle();
        await Task.WhenAll(pendingWrite, reauthWrite, emailWrite, webAuthnWrite);

        (await reauthWrite).Should().BeTrue();
        (await emailWrite).Sent.Should().BeTrue();
        var emailIssue = await IssueEmailCode();
        emailIssue.Sent.Should().BeFalse();
        var userHandle = await webAuthnWrite;

        await using var reader = database.CreateContext();
        var properties = await reader.AuthUserProperties.AsNoTracking().SingleAsync(x => x.UserId == 42);
        properties.PendingOtpSecret.Should().Be("PENDING-SECRET");
        properties.ReauthPasswordAttempts.Should().Be(1);
        properties.EmailAuthCodePurpose.Should().Be(EmailAuthCodePurpose.Reauthentication);
        properties.WebAuthnUserHandle.Should().Equal(userHandle);
    }

    [Fact]
    public async Task Migration_WhenDuplicateRowsExist_FailsWithoutDeletingSecurityState()
    {
        await using var database = await PostgresIdentityDatabase.CreateAsync();
        await using (var context = database.CreateContext())
        {
            var migrations = context.Database.GetMigrations().ToList();
            var uniqueUserIdMigration = migrations.Single(x => x.EndsWith(
                "_EnforceUniqueAuthUserPropertiesUserId", StringComparison.Ordinal));
            var previousMigration = migrations[migrations.IndexOf(uniqueUserIdMigration) - 1];
            var migrator = context.GetService<IMigrator>();

            await migrator.MigrateAsync(previousMigration);
            context.AuthUserProperties.AddRange(
                new AuthUserProperty { UserId = 42, OtpEnabled = true, OtpSecret = "FIRST-SECRET" },
                new AuthUserProperty { UserId = 42, OtpEnabled = true, OtpSecret = "SECOND-SECRET" });
            await context.SaveChangesAsync();

            var error = await Record.ExceptionAsync(() => migrator.MigrateAsync(uniqueUserIdMigration));
            error.Should().NotBeNull();
            error!.GetBaseException().Should().BeOfType<PostgresException>()
                .Which.MessageText.Should().Contain("Reconcile the security state");
        }

        await using var reader = database.CreateContext();
        var rows = await reader.AuthUserProperties.AsNoTracking()
            .Where(x => x.UserId == 42)
            .OrderBy(x => x.Id)
            .ToListAsync();
        rows.Should().HaveCount(2);
        rows.Select(x => x.OtpSecret).Should().BeEquivalentTo("FIRST-SECRET", "SECOND-SECRET");
    }

    private sealed class TwoReaderBarrierInterceptor(int participantCount = 2) : DbCommandInterceptor
    {
        private readonly TaskCompletionSource _bothReadersCompleted =
            new(TaskCreationOptions.RunContinuationsAsynchronously);
        private int _readerCount;

        public override async ValueTask<DbDataReader> ReaderExecutedAsync(
            DbCommand command,
            CommandExecutedEventData eventData,
            DbDataReader result,
            CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("SELECT", StringComparison.OrdinalIgnoreCase)
                && command.CommandText.Contains("AuthUserProperties", StringComparison.Ordinal))
            {
                if (Interlocked.Increment(ref _readerCount) == participantCount)
                {
                    _bothReadersCompleted.TrySetResult();
                }

                await _bothReadersCompleted.Task.WaitAsync(TimeSpan.FromSeconds(10), cancellationToken);
            }

            return result;
        }
    }
}
