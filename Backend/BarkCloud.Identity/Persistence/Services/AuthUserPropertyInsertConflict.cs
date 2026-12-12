using Microsoft.EntityFrameworkCore;

using Npgsql;

namespace BarkCloud.Identity.Persistence.Services;

internal static class AuthUserPropertyInsertConflict
{
    internal const string UserIdIndexName = "IX_AuthUserProperties_UserId";

    internal static bool IsUserIdConflict(DbUpdateException exception) =>
        exception.GetBaseException() is PostgresException
        {
            SqlState: PostgresErrorCodes.UniqueViolation,
            ConstraintName: UserIdIndexName
        };
}
