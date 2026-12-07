using System.Security.Cryptography;
using System.Text;

using BarkCloud.Identity.Domain;
using BarkCloud.Identity.Persistence.Contexts;
using BarkCloud.Identity.Persistence.Exceptions;

using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Identity.Persistence.Services;

public class AuthPropertiesStorage : IAuthPropertiesStorage
{
    private const int EmailAuthCodeMaxAttempts = 5;
    private static readonly TimeSpan EmailAuthCodeLifetime = TimeSpan.FromMinutes(5);
    private static readonly TimeSpan EmailAuthCodeResendCooldown = TimeSpan.FromSeconds(60);
    private const int ReauthPasswordMaxAttempts = 5;
    private static readonly TimeSpan ReauthPasswordWindow = TimeSpan.FromMinutes(15);

    private readonly IdentityContext _context;

    public AuthPropertiesStorage(IdentityContext context)
    {
        _context = context;
    }

    public async Task<bool> CheckOtpEnabled(long userId)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId);

        return props is not null && props.OtpEnabled;
    }

    /// <summary>
    /// Сохраняет секрет Authenticator как ожидающий подтверждения. Действующие <c>OtpSecret</c>/<c>OtpEnabled</c> не меняются.
    /// </summary>
    public async Task SetPendingOtpSecret(long userId, string secretKey, DateTime expiresAt,
        CancellationToken cancellationToken = default, long securityStateVersion = 0)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId, cancellationToken);

        if (props is null)
        {
            props = new AuthUserProperty()
            {
                OtpEnabled = false,
                UserId = userId,
                PendingOtpSecret = secretKey,
                PendingOtpSecretExpiresAt = expiresAt,
                PendingOtpSecurityStateVersion = securityStateVersion
            };

            await _context.AuthUserProperties.AddAsync(props, cancellationToken);
            try
            {
                await _context.SaveChangesAsync(cancellationToken);
                return;
            }
            catch (DbUpdateException exception) when (AuthUserPropertyInsertConflict.IsUserIdConflict(exception))
            {
                _context.Entry(props).State = EntityState.Detached;
                props = await _context.AuthUserProperties.FirstAsync(x => x.UserId == userId, cancellationToken);
                props.PendingOtpSecret = secretKey;
                props.PendingOtpSecretExpiresAt = expiresAt;
                props.PendingOtpSecurityStateVersion = securityStateVersion;
                await _context.SaveChangesAsync(cancellationToken);
                return;
            }
        }

        props.PendingOtpSecret = secretKey;
        props.PendingOtpSecretExpiresAt = expiresAt;
        props.PendingOtpSecurityStateVersion = securityStateVersion;

        await _context.SaveChangesAsync(cancellationToken);
    }

    /// <summary>
    /// Атомарно делает подтверждённый ожидающий секрет действующим и включает Authenticator.
    /// Возвращает false, если ожидающий секрет успели заменить или сбросить после проверки кода.
    /// </summary>
    public async Task<bool> ActivatePendingOtpSecret(long userId, string verifiedSecret,
        CancellationToken cancellationToken = default, long acceptedTotpStep = -1,
        long expectedSecurityStateVersion = 0)
    {
        var updated = await _context.AuthUserProperties
            .Where(x => x.UserId == userId && x.PendingOtpSecret == verifiedSecret
                        && x.SelectedOtpType == OtpType.Authenticator
                        && x.PendingOtpSecurityStateVersion == expectedSecurityStateVersion
                        && x.PendingOtpSecretExpiresAt > DateTime.UtcNow)
            .ExecuteUpdateAsync(s => s
                .SetProperty(x => x.OtpSecret, x => x.PendingOtpSecret)
                .SetProperty(x => x.OtpEnabled, true)
                .SetProperty(x => x.OtpSecretGeneration, x => x.OtpSecretGeneration + 1)
                .SetProperty(x => x.LastAcceptedTotpStep,
                    acceptedTotpStep < 0 ? (long?)null : acceptedTotpStep)
                .SetProperty(x => x.PendingOtpSecret, (string?)null)
                .SetProperty(x => x.PendingOtpSecretExpiresAt, (DateTime?)null)
                .SetProperty(x => x.PendingOtpSecurityStateVersion, 0), cancellationToken);

        return updated == 1;
    }

    public async Task<bool> TryConsumeTotpStep(long userId, string secret, long generation, long timeStep,
        CancellationToken cancellationToken = default)
    {
        var updated = await _context.AuthUserProperties
            .Where(x => x.UserId == userId && x.OtpEnabled && x.OtpSecret == secret
                        && x.OtpSecretGeneration == generation
                        && (x.LastAcceptedTotpStep == null || x.LastAcceptedTotpStep < timeStep))
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.LastAcceptedTotpStep, timeStep), cancellationToken);

        return updated == 1;
    }

    /// <summary>
    /// Атомарно занимает одну попытку ввода пароля при повторной аутентификации (до самой проверки пароля —
    /// параллельный перебор не превысит лимит). Не более <see cref="ReauthPasswordMaxAttempts"/> попыток за окно
    /// <see cref="ReauthPasswordWindow"/>, которое открывается первой попыткой. Возвращает false, если лимит окна исчерпан.
    /// </summary>
    public async Task<bool> TryReserveReauthPasswordAttempt(long userId, CancellationToken cancellationToken = default)
    {
        var now = DateTime.UtcNow;
        DateTime? newWindowEndsAt = now + ReauthPasswordWindow;

        var reserved = await ReserveReauthPasswordAttemptAsync(userId, now, newWindowEndsAt, cancellationToken);

        if (reserved == 1)
        {
            return true;
        }

        if (await _context.AuthUserProperties.AnyAsync(x => x.UserId == userId, cancellationToken))
        {
            // Другая операция могла создать строку после условного обновления.
            return await ReserveReauthPasswordAttemptAsync(userId, now, newWindowEndsAt, cancellationToken) == 1;
        }

        // У пользователя ещё нет настроек 2FA: создаём строку сразу с первой занятой попыткой.
        var props = new AuthUserProperty
        {
            UserId = userId,
            ReauthPasswordAttempts = 1,
            ReauthPasswordWindowEndsAt = newWindowEndsAt
        };
        await _context.AuthUserProperties.AddAsync(props, cancellationToken);
        try
        {
            await _context.SaveChangesAsync(cancellationToken);
            return true;
        }
        catch (DbUpdateException exception) when (AuthUserPropertyInsertConflict.IsUserIdConflict(exception))
        {
            _context.Entry(props).State = EntityState.Detached;
            reserved = await ReserveReauthPasswordAttemptAsync(userId, now, newWindowEndsAt, cancellationToken);
            if (reserved == 1)
            {
                return true;
            }

            if (await _context.AuthUserProperties.AnyAsync(x => x.UserId == userId, cancellationToken))
            {
                return false;
            }

            throw;
        }
    }

    private Task<int> ReserveReauthPasswordAttemptAsync(long userId, DateTime now, DateTime? newWindowEndsAt,
        CancellationToken cancellationToken) =>
        _context.AuthUserProperties
            .Where(x => x.UserId == userId
                        && (x.ReauthPasswordWindowEndsAt == null
                            || x.ReauthPasswordWindowEndsAt <= now
                            || x.ReauthPasswordAttempts < ReauthPasswordMaxAttempts))
            .ExecuteUpdateAsync(s => s
                .SetProperty(x => x.ReauthPasswordAttempts,
                    x => x.ReauthPasswordWindowEndsAt == null || x.ReauthPasswordWindowEndsAt <= now
                        ? 1
                        : x.ReauthPasswordAttempts + 1)
                .SetProperty(x => x.ReauthPasswordWindowEndsAt,
                    x => x.ReauthPasswordWindowEndsAt == null || x.ReauthPasswordWindowEndsAt <= now
                        ? newWindowEndsAt
                        : x.ReauthPasswordWindowEndsAt), cancellationToken);

    /// <summary>Сбрасывает счётчик попыток после успешной проверки пароля.</summary>
    public async Task ResetReauthPasswordAttempts(long userId, CancellationToken cancellationToken = default)
    {
        await _context.AuthUserProperties
            .Where(x => x.UserId == userId)
            .ExecuteUpdateAsync(s => s
                .SetProperty(x => x.ReauthPasswordAttempts, 0)
                .SetProperty(x => x.ReauthPasswordWindowEndsAt, (DateTime?)null), cancellationToken);
    }

    public async Task<string?> GetOtpSecretKey(long userId, CancellationToken cancellationToken = default)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId, cancellationToken);

        if (props is null)
        {
            throw new OtpNotCreatedException();
        }

        return props.OtpSecret;
    }

    public async Task EnableEmailOtp(long userId, CancellationToken cancellationToken = default)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId, cancellationToken);

        if (props is null)
        {
            throw new OtpNotCreatedException();
        }

        props.EmailOtpEnabled = true;

        await _context.SaveChangesAsync(cancellationToken);
    }

    public async Task<AuthUserProperty?> GetUserAuthProperties(long userId, CancellationToken cancellationToken = default)
    {
        return await _context.AuthUserProperties.Where(x => x.UserId == userId).FirstOrDefaultAsync(cancellationToken);
    }

    /// <summary>Читает независимый снимок настроек, актуальный после ожидания блокировки владельца.</summary>
    public async Task<AuthUserProperty?> GetUserAuthPropertiesSnapshot(long userId,
        CancellationToken cancellationToken = default)
    {
        return await _context.AuthUserProperties.AsNoTracking()
            .Where(x => x.UserId == userId)
            .FirstOrDefaultAsync(cancellationToken);
    }

    public async Task DisableOtp(long userId, CancellationToken cancellationToken = default)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId, cancellationToken);

        if (props is null)
        {
            throw new OtpNotCreatedException();
        }

        props.OtpEnabled = false;
        props.PendingOtpSecret = null;
        props.PendingOtpSecretExpiresAt = null;

        await _context.SaveChangesAsync(cancellationToken);
    }

    public async Task DisableEmailOtp(long userId, CancellationToken cancellationToken = default)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId, cancellationToken);

        if (props is null)
        {
            throw new OtpNotCreatedException();
        }

        props.EmailOtpEnabled = false;

        await _context.SaveChangesAsync(cancellationToken);
    }

    /// <summary>
    /// Выдаёт одноразовый email-код: заменяет прежний, задаёт срок и обнуляет счётчик попыток.
    /// Возвращает false, если код того же назначения уже выдан менее <see cref="EmailAuthCodeResendCooldown"/> назад —
    /// тогда прежний код остаётся в силе, а новое письмо отправлять не нужно.
    /// </summary>
    public async Task<bool> TryIssueEmailAuthCode(long userId, EmailAuthCodePurpose purpose, string code,
        CancellationToken cancellationToken = default)
    {
        var issue = await TryIssueEmailAuthCodeWithSnapshot(userId, purpose, code, cancellationToken);
        return issue.Sent;
    }

    public async Task<EmailAuthCodeIssueResult> TryIssueEmailAuthCodeWithSnapshot(long userId,
        EmailAuthCodePurpose purpose, string code, CancellationToken cancellationToken = default, Guid? requestId = null)
    {
        var now = DateTime.UtcNow;
        var cooldownBorder = now - EmailAuthCodeResendCooldown;
        var expiresAt = now + EmailAuthCodeLifetime;

        var result = await TryUpdateEmailAuthCodeAsync(userId, purpose, code, requestId, now, cooldownBorder,
            expiresAt, cancellationToken);
        if (result is not null)
        {
            return result;
        }

        if (await _context.AuthUserProperties.AnyAsync(x => x.UserId == userId, cancellationToken))
        {
            // Другая операция могла создать строку после первого условного обновления.
            result = await TryUpdateEmailAuthCodeAsync(userId, purpose, code, requestId, now, cooldownBorder,
                expiresAt, cancellationToken);
            if (result is not null)
            {
                return result;
            }

            throw new InvalidOperationException("Email OTP issuance snapshot is missing.");
        }

        var props = new AuthUserProperty
        {
            UserId = userId,
            LastEmailAuthCode = code,
            EmailAuthCodePurpose = purpose,
            EmailAuthCodeRequestId = requestId,
            EmailAuthCodeIssuedAt = now,
            EmailAuthCodeExpiresAt = expiresAt
        };
        await _context.AuthUserProperties.AddAsync(props, cancellationToken);
        try
        {
            await _context.SaveChangesAsync(cancellationToken);
            return new EmailAuthCodeIssueResult(true, now, RemainingResendSeconds(now));
        }
        catch (DbUpdateException exception) when (AuthUserPropertyInsertConflict.IsUserIdConflict(exception))
        {
            _context.Entry(props).State = EntityState.Detached;
            result = await TryUpdateEmailAuthCodeAsync(userId, purpose, code, requestId, now, cooldownBorder,
                expiresAt, cancellationToken);
            if (result is not null)
            {
                return result;
            }

            if (await _context.AuthUserProperties.AnyAsync(x => x.UserId == userId, cancellationToken))
            {
                throw new InvalidOperationException("Email OTP issuance snapshot is missing.");
            }

            throw;
        }
    }

    private async Task<EmailAuthCodeIssueResult?> TryUpdateEmailAuthCodeAsync(long userId, EmailAuthCodePurpose purpose,
        string code, Guid? requestId, DateTime now, DateTime cooldownBorder, DateTime expiresAt,
        CancellationToken cancellationToken)
    {
        var updated = await UpdateEmailAuthCodeAsync(userId, purpose, code, requestId, now, cooldownBorder,
            expiresAt, cancellationToken);
        if (updated == 1)
        {
            return new EmailAuthCodeIssueResult(true, now, RemainingResendSeconds(now));
        }

        var issuedAt = await FindEmailAuthCodeIssuedAtAsync(userId, purpose, requestId, cancellationToken);
        return issuedAt is { } existingIssue
            ? new EmailAuthCodeIssueResult(false, existingIssue, RemainingResendSeconds(existingIssue))
            : null;
    }

    private Task<int> UpdateEmailAuthCodeAsync(long userId, EmailAuthCodePurpose purpose, string code,
        Guid? requestId, DateTime now, DateTime cooldownBorder, DateTime expiresAt,
        CancellationToken cancellationToken) =>
        _context.AuthUserProperties
            .Where(x => x.UserId == userId
                        && (x.EmailAuthCodePurpose != purpose
                            || x.EmailAuthCodeRequestId != requestId
                            || x.EmailAuthCodeIssuedAt == null
                            || x.EmailAuthCodeIssuedAt <= cooldownBorder))
            .ExecuteUpdateAsync(s => s
                .SetProperty(x => x.LastEmailAuthCode, code)
                .SetProperty(x => x.EmailAuthCodePurpose, (EmailAuthCodePurpose?)purpose)
                .SetProperty(x => x.EmailAuthCodeRequestId, requestId)
                .SetProperty(x => x.EmailAuthCodeIssuedAt, (DateTime?)now)
                .SetProperty(x => x.EmailAuthCodeExpiresAt, (DateTime?)expiresAt)
                .SetProperty(x => x.EmailAuthCodeAttempts, 0), cancellationToken);

    private Task<DateTime?> FindEmailAuthCodeIssuedAtAsync(long userId, EmailAuthCodePurpose purpose,
        Guid? requestId, CancellationToken cancellationToken) =>
        _context.AuthUserProperties.AsNoTracking()
            .Where(x => x.UserId == userId && x.EmailAuthCodePurpose == purpose
                        && x.EmailAuthCodeRequestId == requestId
                        && x.EmailAuthCodeIssuedAt != null)
            .Select(x => x.EmailAuthCodeIssuedAt)
            .FirstOrDefaultAsync(cancellationToken);

    private static int RemainingResendSeconds(DateTime issuedAt) =>
        Math.Max(1, (int)Math.Ceiling((issuedAt + EmailAuthCodeResendCooldown - DateTime.UtcNow).TotalSeconds));

    /// <summary>
    /// Резервирует попытку для неизменяемого снимка выдачи и возвращает его, только если введённый код совпал.
    /// </summary>
    public async Task<ValidatedEmailAuthCode?> TryValidateAndReserveEmailAuthCode(long userId, EmailAuthCodePurpose purpose,
        string? code, CancellationToken cancellationToken = default, Guid? requestId = null)
    {
        if (string.IsNullOrEmpty(code))
        {
            return null;
        }

        var now = DateTime.UtcNow;

        var issuance = await _context.AuthUserProperties
            .AsNoTracking()
            .Where(x => x.UserId == userId && x.EmailAuthCodePurpose == purpose
                        && x.EmailAuthCodeRequestId == requestId
                        && x.LastEmailAuthCode != null && x.EmailAuthCodeIssuedAt != null
                        && x.EmailAuthCodeExpiresAt > now && x.EmailAuthCodeAttempts < EmailAuthCodeMaxAttempts)
            .Select(x => new
            {
                x.LastEmailAuthCode,
                IssuedAt = x.EmailAuthCodeIssuedAt!.Value,
                ExpiresAt = x.EmailAuthCodeExpiresAt!.Value
            })
            .FirstOrDefaultAsync(cancellationToken);

        if (issuance is null)
        {
            return null;
        }

        // Перевыдача между SELECT и UPDATE не должна связать прежний снимок с новым кодом.
        var reserved = await _context.AuthUserProperties
            .Where(x => x.UserId == userId
                        && x.EmailAuthCodePurpose == purpose
                        && x.EmailAuthCodeRequestId == requestId
                        && x.LastEmailAuthCode == issuance.LastEmailAuthCode
                        && x.EmailAuthCodeIssuedAt == issuance.IssuedAt
                        && x.EmailAuthCodeExpiresAt == issuance.ExpiresAt
                        && x.EmailAuthCodeExpiresAt > now
                        && x.EmailAuthCodeAttempts < EmailAuthCodeMaxAttempts)
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.EmailAuthCodeAttempts, x => x.EmailAuthCodeAttempts + 1), cancellationToken);

        if (reserved != 1)
        {
            return null;
        }

        if (!CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(issuance.LastEmailAuthCode!), Encoding.UTF8.GetBytes(code)))
        {
            return null;
        }

        return new ValidatedEmailAuthCode(userId, purpose, issuance.LastEmailAuthCode!, issuance.IssuedAt,
            issuance.ExpiresAt, requestId);
    }

    /// <summary>Потребляет только ранее проверенную выдачу внутри транзакции владельца операции.</summary>
    public async Task<bool> TryConsumeValidatedEmailAuthCode(ValidatedEmailAuthCode validatedCode,
        CancellationToken cancellationToken = default)
    {
        var now = DateTime.UtcNow;
        var consumed = await _context.AuthUserProperties
            .Where(x => x.UserId == validatedCode.UserId
                        && x.EmailAuthCodePurpose == validatedCode.Purpose
                        && x.EmailAuthCodeRequestId == validatedCode.RequestId
                        && x.LastEmailAuthCode == validatedCode.Code
                        && x.EmailAuthCodeIssuedAt == validatedCode.IssuedAt
                        && x.EmailAuthCodeExpiresAt == validatedCode.ExpiresAt
                        && x.EmailAuthCodeExpiresAt > now
                        && x.EmailAuthCodeAttempts <= EmailAuthCodeMaxAttempts)
            .ExecuteUpdateAsync(s => s
                .SetProperty(x => x.LastEmailAuthCode, (string?)null)
                .SetProperty(x => x.EmailAuthCodePurpose, (EmailAuthCodePurpose?)null)
                .SetProperty(x => x.EmailAuthCodeRequestId, (Guid?)null)
                .SetProperty(x => x.EmailAuthCodeIssuedAt, (DateTime?)null)
                .SetProperty(x => x.EmailAuthCodeExpiresAt, (DateTime?)null)
                .SetProperty(x => x.EmailAuthCodeAttempts, 0), cancellationToken);

        return consumed == 1;
    }

    public async Task UpdateOptType(OtpType type, long userId, CancellationToken cancellationToken = default)
    {
        var props = await _context.AuthUserProperties.FirstOrDefaultAsync(x => x.UserId == userId, cancellationToken);

        if (props is null)
        {
            throw new OtpNotCreatedException();
        }

        props.SelectedOtpType = type;

        await _context.SaveChangesAsync(cancellationToken);
    }

    /// <summary>
    /// Удаляет 2FA-свойства пользователя (при удалении аккаунта).
    /// </summary>
    public async Task DeleteByUserId(long userId)
    {
        await _context.AuthUserProperties.Where(x => x.UserId == userId).ExecuteDeleteAsync();
    }
}
