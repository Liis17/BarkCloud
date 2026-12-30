namespace BarkCloud.Files.Domain;

/// <summary>Порядок файлов в листингах. Значения совпадают с proto FileSort и хранятся в БД.</summary>
public enum FileSort
{
    Default = 0,
    Name = 1,
    UploadedAt = 2,
    TakenAt = 3,
    Type = 4
}
