namespace BarkCloud.Files.Domain;

/// <summary>
/// Личные настройки отображения папки: вид и сортировка. Корень владельца не материализуется
/// в <see cref="CloudDirectory"/>, поэтому настройки лежат отдельно, а корню соответствует Guid.Empty.
/// </summary>
public class DirectoryViewSettings
{
    public long OwnerId { get; set; }

    public Guid DirectoryId { get; set; }

    public DirectoryViewMode Mode { get; set; }

    public FileSort Sort { get; set; }

    public bool SortDescending { get; set; }
}
