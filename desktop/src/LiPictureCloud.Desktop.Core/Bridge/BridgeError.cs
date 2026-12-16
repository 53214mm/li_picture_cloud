namespace LiPictureCloud.Desktop.Core.Bridge;

public sealed class BridgeError(string code) : Exception
{
    public string Code { get; } = code;
}
