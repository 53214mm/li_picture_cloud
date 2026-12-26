namespace LiPictureCloud.Desktop.Core.Bridge;

public sealed class BridgeError(string code, object? details = null) : Exception
{
    public string Code { get; } = code;
    public object? Details { get; } = details;
}
