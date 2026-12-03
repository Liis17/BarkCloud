namespace BarkCloud.Files.Domain;

/// <summary>Личная оценка владельца оригинала по шкале от 1 до 5.</summary>
public class FileRating
{
    public long OwnerId { get; set; }

    public Guid FileId { get; set; }

    public int Value { get; set; }
}
