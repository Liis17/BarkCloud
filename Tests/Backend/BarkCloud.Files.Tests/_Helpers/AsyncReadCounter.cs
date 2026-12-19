using System.Data.Common;
using Microsoft.EntityFrameworkCore.Diagnostics;

namespace BarkCloud.Files.Tests._Helpers;

internal sealed class AsyncReadCounter : DbCommandInterceptor
{
    public int Count { get; private set; }
    public void Reset() => Count = 0;

    public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
        DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result,
        CancellationToken cancellationToken = default)
    {
        Count++;
        return new(result);
    }
}
