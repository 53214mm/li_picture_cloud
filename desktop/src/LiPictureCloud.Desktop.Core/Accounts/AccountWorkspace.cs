namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed class AccountWorkspace(LocalPaths paths, long userId)
{
    public string Root { get; } = paths.UserDir(userId);
    public string CredentialFile => Path.Combine(Root, "device.bin");
}
