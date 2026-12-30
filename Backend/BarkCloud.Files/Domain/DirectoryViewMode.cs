namespace BarkCloud.Files.Domain;

/// <summary>Вид содержимого папки. Значения совпадают с proto DirectoryViewMode и хранятся в БД.</summary>
public enum DirectoryViewMode
{
    Default = 0,
    List = 1,
    Grid = 2
}
