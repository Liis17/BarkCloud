using Fido2NetLib;
using Fido2NetLib.Objects;
using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using BarkCloud.Identity.Services;
using BarkCloud.Identity.Settings;
using BarkCloud.Shared.Identity;

if (!Console.IsInputRedirected || !Console.IsOutputRedirected)
    return 1;

var privateKey = Environment.GetEnvironmentVariable("JWT_PRIVATE_KEY_FILE");
try
{
    // Validate before the launcher exposes the gRPC listener. JwtService owns its cached key.
    RsaJwtKeys.LoadSigningKey(privateKey).Rsa?.Dispose();
}
catch (Exception error)
{
    Console.Error.WriteLine($"Crypto startup: {error.GetType().Name}");
    return 1;
}

var pipeConfig = Environment.GetEnvironmentVariable("IDENTITY_CRYPTO_PIPE") == "true";
Dictionary<string,string>? settings = null;
if (pipeConfig)
{
    Console.WriteLine("ready");
    settings = JsonSerializer.Deserialize<Dictionary<string,string>>(Console.ReadLine() ?? "");
    if (settings?.GetValueOrDefault("op") != "configure") return 1;
}
string? Setting(string key) => settings?.GetValueOrDefault(key) ?? Environment.GetEnvironmentVariable(key);
var jwt = new JwtService(new JwtSettings
{
    Issuer = Required("JwtSettings__Issuer"),
    Audience = Required("JwtSettings__Audience"),
    ExpiryMinutes = int.Parse(Required("JwtSettings__ExpiryMinutes")),
    PrivateKeyFile = privateKey
});
var webAuthnRpId = Setting("WebAuthn__RpId") ?? "localhost";
var webAuthnServerName = Setting("WebAuthn__ServerName") ?? "BarkCloud";
// Origins хранится одной строкой (через запятую). Если пусто — выводим из RP ID.
var webAuthnOriginsRaw = Setting("WebAuthn__Origins");
var webAuthnOrigins = string.IsNullOrWhiteSpace(webAuthnOriginsRaw)
    ? [$"https://{webAuthnRpId}"]
    : webAuthnOriginsRaw.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
var androidCertificateFingerprint = Setting("BarkCloud__AndroidCertificateSha256Fingerprint");
if (!string.IsNullOrWhiteSpace(androidCertificateFingerprint))
{
    var fingerprintHex = androidCertificateFingerprint
        .Replace(":", "", StringComparison.Ordinal)
        .Replace(" ", "", StringComparison.Ordinal)
        .Trim();
    if (fingerprintHex.Length != 64 || !fingerprintHex.All(Uri.IsHexDigit))
        throw new InvalidOperationException(
            "BarkCloud:AndroidCertificateSha256Fingerprint must be a 32-byte SHA-256 fingerprint in hexadecimal.");

    var apkKeyHash = Convert.ToBase64String(Convert.FromHexString(fingerprintHex))
        .TrimEnd('=')
        .Replace("+", "-", StringComparison.Ordinal)
        .Replace("/", "_", StringComparison.Ordinal);
    webAuthnOrigins = [.. webAuthnOrigins, $"android:apk-key-hash:{apkKeyHash}"];
}

IFido2 fido2 = new Fido2(new Fido2Configuration
{
    RPID = webAuthnRpId,
    RPName = webAuthnServerName,
    Origins = new HashSet<string>(webAuthnOrigins)
});

var registry = ServiceCredentialRegistry.Parse(Environment.GetEnvironmentVariable("SERVICE_CREDENTIALS"));
// Only the four user RPC workers can submit password work. Keep the pipe reader free
// for JWTs even on a single CPU, and serialize access to JwtService and FIDO2 there.
const int userWorkers = 4;
using var passwords = new BlockingCollection<(string Op, JsonElement Request)>(userWorkers);
var workers = new Thread[Math.Clamp(Environment.ProcessorCount - 1, 1, userWorkers)];
for (var i = 0; i < workers.Length; i++)
{
    workers[i] = new Thread(() =>
    {
        foreach (var (op, request) in passwords.GetConsumingEnumerable())
            Respond(op, request);
    }) { IsBackground = true };
    workers[i].Start();
}
if (pipeConfig) Reply(settings!["requestId"], true);
else Console.WriteLine("ready");
while (Console.ReadLine() is { } line)
{
    try
    {
        using var doc = JsonDocument.Parse(line);
        var op = doc.RootElement.GetProperty("op").GetString();
        if (op is "hash" or "verify")
            passwords.Add((op, doc.RootElement.Clone()));
        else
            Respond(op ?? "decode", doc.RootElement);
    }
    catch (Exception error)
    {
        Console.Error.WriteLine($"Crypto decode: {error.GetType().Name}");
        Console.WriteLine("null");
    }
}
passwords.CompleteAdding();
foreach (var worker in workers) worker.Join();
return 0;

static void Reply(string? id, object? result)
{
    // A single synchronous WriteLine keeps each reply intact across threads.
    Console.WriteLine(id is null ? JsonSerializer.Serialize(result) : JsonSerializer.Serialize(new { id, result }));
}

void Respond(string operation, JsonElement request)
{
    var id = request.TryGetProperty("requestId", out var value) ? value.GetString() : null;
    try
    {
        Reply(id, Execute(operation, request));
    }
    catch (Exception error)
    {
        // Never log RPC arguments, secrets, tokens or exception text from cryptographic providers.
        var label = operation is "match" or "service" or "user" or "assertion" or "hash" or "verify"
            or "totp" or "enrollTotp" or "registration" or "attest" or "verifyAssertion" or "refresh" or "code"
            ? operation : "decode";
        Console.Error.WriteLine($"Crypto {label}: {error.GetType().Name}");
        Reply(id, null);
    }
}

string Required(string name) => Setting(name) is { Length: > 0 } value
    ? value : throw new InvalidOperationException(name);

object Execute(string operation, JsonElement request)
{
    string Text(string key) => request.GetProperty(key).GetString() ?? throw new FormatException();
    long Id(string key) => request.GetProperty(key).GetInt64();
    switch (operation)
    {
        case "match":
            var candidate = Encoding.UTF8.GetBytes(Text("credential"));
            foreach (var (service, secret) in registry)
                if (CryptographicOperations.FixedTimeEquals(candidate, Encoding.UTF8.GetBytes(secret)))
                    return new { caller = (int)service };
            return new { caller = 0 };
        case "service":
            var (token, expires) = jwt.GenerateServiceToken((ServiceId)request.GetProperty("caller").GetInt32(),
                (ServiceId)request.GetProperty("target").GetInt32());
            return new { token, seconds = expires.ToUnixTimeSeconds(), nanos = expires.Ticks % TimeSpan.TicksPerSecond * 100 };
        case "user":
            var result = jwt.GenerateUserToken(Id("user"), Text("device"), Id("session"));
            return new { token = result.Value, seconds = result.ExpirationDate.Seconds, nanos = result.ExpirationDate.Nanos };
        case "registration":
            var creation = fido2.RequestNewCredential(new RequestNewCredentialParams
            {
                User = new Fido2User
                {
                    Id = Convert.FromBase64String(Text("handle")),
                    Name = Text("username"),
                    DisplayName = Text("display")
                },
                ExcludeCredentials = request.GetProperty("exclude").EnumerateArray()
                    .Select(id => new PublicKeyCredentialDescriptor(id.GetBytesFromBase64())).ToList(),
                AuthenticatorSelection = new AuthenticatorSelection
                {
                    ResidentKey = ResidentKeyRequirement.Required,
                    UserVerification = UserVerificationRequirement.Required
                },
                AttestationPreference = AttestationConveyancePreference.None,
                Extensions = new AuthenticationExtensionsClientInputs { CredProps = true }
            });
            return new { options = creation.ToJson() };
        case "attest":
            try
            {
                var attestation = JsonSerializer.Deserialize<AuthenticatorAttestationRawResponse>(Text("attestation"));
                if (attestation is null)
                    return new { valid = false };
                var credential = fido2.MakeNewCredentialAsync(new MakeNewCredentialParams
                {
                    AttestationResponse = attestation,
                    OriginalOptions = CredentialCreateOptions.FromJson(Text("options")),
                    // Identity checks global uniqueness with the unique index in the insertion transaction.
                    IsCredentialIdUniqueToUserCallback = (args, _) =>
                        Task.FromResult(args.CredentialId.Length > 0 && args.CredentialId.SequenceEqual(attestation.RawId))
                }).GetAwaiter().GetResult();
                return new { valid = true, id = credential.Id, key = credential.PublicKey,
                    counter = credential.SignCount, guid = credential.AaGuid, format = credential.AttestationFormat };
            }
            catch (Exception error) when (error is JsonException or Fido2VerificationException or FormatException)
            {
                return new { valid = false };
            }
        case "assertion":
            var options = fido2.GetAssertionOptions(new GetAssertionOptionsParams
            {
                AllowedCredentials = request.TryGetProperty("allowed", out var allowed)
                    ? allowed.EnumerateArray().Select(id => new PublicKeyCredentialDescriptor(id.GetBytesFromBase64())).ToList()
                    : new List<PublicKeyCredentialDescriptor>(),
                UserVerification = UserVerificationRequirement.Required
            });
            return new { options = options.ToJson() };
        case "code":
            return new { value = CodeGenerator.GenerateDigitalCode(6) };
        case "refresh":
            return new { value = RefreshTokenGenerator.GenerateRefreshToken() };
        case "verifyAssertion":
            try
            {
                var assertion = JsonSerializer.Deserialize<AuthenticatorAssertionRawResponse>(Text("assertion"));
                var expected = Convert.FromBase64String(Text("credential"));
                var handle = Convert.FromBase64String(Text("handle"));
                if (assertion?.RawId is not { Length: > 0 } raw || !raw.SequenceEqual(expected) || handle.Length == 0)
                    return new { valid = false };
                var check = fido2.MakeAssertionAsync(new MakeAssertionParams
                {
                    AssertionResponse = assertion,
                    OriginalOptions = AssertionOptions.FromJson(Text("options")),
                    StoredPublicKey = Convert.FromBase64String(Text("key")),
                    StoredSignatureCounter = request.GetProperty("counter").GetUInt32(),
                    IsUserHandleOwnerOfCredentialIdCallback = (args, _) =>
                        Task.FromResult(handle.SequenceEqual(args.UserHandle) && expected.SequenceEqual(args.CredentialId))
                }).GetAwaiter().GetResult();
                return new { valid = true, counter = check.SignCount };
            }
            catch (Exception error) when (error is Fido2VerificationException or JsonException or FormatException or ArgumentException)
            {
                return new { valid = false };
            }
        case "hash":
            return new { hash = PasswordHasher.HashPassword(Text("password")) };
        case "verify":
            return new { valid = PasswordHasher.VerifyPassword(Text("password"), Text("hash")) };
        case "enrollTotp":
            var seed = OtpNet.Base32Encoding.ToString(OtpNet.KeyGeneration.GenerateRandomKey(20));
            var otpUri = new OtpNet.OtpUri(OtpNet.OtpType.Totp, seed, Text("username"), "BarkCloud");
            using (var generator = new QRCoder.QRCodeGenerator())
            using (var data = generator.CreateQrCode(otpUri.ToString(), QRCoder.QRCodeGenerator.ECCLevel.Q))
            using (var qr = new QRCoder.Base64QRCode(data))
                return new { seed, image = qr.GetGraphic(20) };
        case "totp":
            var verified = TotpVerificationService.Verify(Id("user"), Text("secret"), Id("generation"), Text("code"));
            return new { step = verified?.TimeStep };
        default:
            throw new FormatException();
    }
}
