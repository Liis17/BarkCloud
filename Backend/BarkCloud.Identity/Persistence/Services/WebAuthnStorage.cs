using BarkCloud.Identity.Domain;
using BarkCloud.Identity.Persistence.Contexts;

using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Identity.Persistence.Services;

public class WebAuthnStorage : IWebAuthnStorage
{
    private readonly IdentityContext _context;

    public WebAuthnStorage(IdentityContext context)
    {
        _context = context;
    }

    public async Task AddCredential(WebAuthnCredential credential)
    {
        await _context.WebAuthnCredentials.AddAsync(credential);
        await _context.SaveChangesAsync();
    }

    public Task<List<WebAuthnCredential>> GetCredentialsByUserId(long userId)
        => _context.WebAuthnCredentials.Where(x => x.UserId == userId).ToListAsync();

    public Task<WebAuthnCredential?> GetCredentialByCredentialId(byte[] credentialId, CancellationToken cancellationToken = default)
        => _context.WebAuthnCredentials.FirstOrDefaultAsync(x => x.CredentialId == credentialId, cancellationToken);

    public async Task<bool> IsCredentialIdUnique(byte[] credentialId)
        => !await _context.WebAuthnCredentials.AnyAsync(x => x.CredentialId == credentialId);

    public async Task<bool> TryUpdateCounter(long id, long expectedCounter, long verifiedCounter,
        CancellationToken cancellationToken = default)
    {
        var updated = await _context.WebAuthnCredentials
            .Where(x => x.Id == id && x.SignatureCounter == expectedCounter)
            .ExecuteUpdateAsync(s => s
                .SetProperty(x => x.SignatureCounter, verifiedCounter)
                .SetProperty(x => x.LastUsedAt, DateTime.UtcNow), cancellationToken);

        return updated == 1;
    }

    public async Task<bool> RemoveCredential(long userId, long id)
    {
        var deleted = await _context.WebAuthnCredentials
            .Where(x => x.UserId == userId && x.Id == id)
            .ExecuteDeleteAsync();

        return deleted > 0;
    }

    public Task<int> RemoveAllCredentials(long userId, CancellationToken cancellationToken = default)
        => _context.WebAuthnCredentials.Where(x => x.UserId == userId).ExecuteDeleteAsync(cancellationToken);

    public async Task<byte[]> GetOrCreateUserHandle(long userId)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId);

        if (props is null)
        {
            var userHandle = Guid.NewGuid().ToByteArray();
            props = new AuthUserProperty
            {
                UserId = userId,
                WebAuthnUserHandle = userHandle
            };

            await _context.AuthUserProperties.AddAsync(props);
            try
            {
                await _context.SaveChangesAsync();
                return userHandle;
            }
            catch (DbUpdateException exception) when (AuthUserPropertyInsertConflict.IsUserIdConflict(exception))
            {
                _context.Entry(props).State = EntityState.Detached;
            }

            return await GetOrAssignUserHandle(userId, null);
        }

        if (props.WebAuthnUserHandle is not { Length: > 0 })
        {
            return await GetOrAssignUserHandle(userId, props.WebAuthnUserHandle);
        }

        return props.WebAuthnUserHandle!;
    }

    private async Task<byte[]> GetOrAssignUserHandle(long userId, byte[]? existingHandle)
    {
        var userHandle = Guid.NewGuid().ToByteArray();
        var emptyHandle = Array.Empty<byte>();
        var updated = await _context.AuthUserProperties
            .Where(x => x.UserId == userId
                        && (x.WebAuthnUserHandle == null
                            || x.WebAuthnUserHandle == emptyHandle
                            || x.WebAuthnUserHandle == existingHandle))
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.WebAuthnUserHandle, userHandle));

        if (updated == 1)
        {
            return userHandle;
        }

        return await _context.AuthUserProperties.AsNoTracking()
            .Where(x => x.UserId == userId)
            .Select(x => x.WebAuthnUserHandle!)
            .SingleAsync();
    }

    public async Task<long?> GetUserIdByUserHandle(byte[] userHandle, CancellationToken cancellationToken = default)
    {
        var props = await _context.AuthUserProperties
            .FirstOrDefaultAsync(x => x.WebAuthnUserHandle == userHandle, cancellationToken);

        return props?.UserId;
    }

    public async Task SaveChallenge(WebAuthnChallenge challenge)
    {
        await _context.WebAuthnChallenges.AddAsync(challenge);
        await _context.SaveChangesAsync();
    }

    public Task<WebAuthnChallenge?> GetChallenge(Guid id, CancellationToken cancellationToken = default)
        => _context.WebAuthnChallenges.FirstOrDefaultAsync(x => x.Id == id, cancellationToken);

    public async Task<bool> TryConsumeAssertionChallenge(Guid id, DateTime expectedExpiresAt,
        CancellationToken cancellationToken = default)
    {
        var now = DateTime.UtcNow;
        var deleted = await _context.WebAuthnChallenges
            .Where(x => x.Id == id
                        && x.Type == WebAuthnChallengeType.Assertion
                        && x.ExpiresAt == expectedExpiresAt
                        && x.ExpiresAt > now)
            .ExecuteDeleteAsync(cancellationToken);

        return deleted == 1;
    }

    public async Task DeleteChallenge(Guid id)
    {
        await _context.WebAuthnChallenges.Where(x => x.Id == id).ExecuteDeleteAsync();
    }
}
