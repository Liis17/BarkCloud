namespace BarkCloud.Shared.Exceptions.Files;

public class FileSortInvalidException : BaseGrpcException
{
    public override string ErrorCode => "8E2C6A41-7D0F-4B95-A3C8-1F6E9B27D054";

    public override string ErrorMessage => "Некорректная сортировка или вид папки";
}
