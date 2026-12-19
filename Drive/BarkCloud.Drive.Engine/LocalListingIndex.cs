namespace BarkCloud.Drive.Engine;

// Индекс одного перечисления каталога. Локальный порядок важен: совпадение по имени
// не имеет меньшего приоритета, чем совпадение по ID, и обе записи могут быть разными.
internal sealed class LocalListingIndex(int capacity)
{
    private readonly Dictionary<string, int> _byId = new(capacity, StringComparer.Ordinal);
    private readonly Dictionary<string, int> _byName = new(capacity, StringComparer.OrdinalIgnoreCase);

    public void Add(int index, string? entryId, string name)
    {
        if (entryId is not null)
            _byId.TryAdd(entryId, index);
        _byName.TryAdd(name, index);
    }

    public int Find(string entryId, string name)
    {
        var byId = _byId.GetValueOrDefault(entryId, int.MaxValue);
        var byName = _byName.GetValueOrDefault(name, int.MaxValue);
        var first = Math.Min(byId, byName);
        return first == int.MaxValue ? -1 : first;
    }
}
