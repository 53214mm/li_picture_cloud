using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Tests.Accounts;

public class AccountWorkspaceTests
{
    [Fact]
    public void UserDirIsUnderSiteRoot()
    {
        var paths = new LocalPaths(SiteKey.Test, Path.GetTempPath());
        var workspace = new AccountWorkspace(paths, 7);
        Assert.Equal(Path.Combine(Path.GetTempPath(), "LiPictureCloud", "test", "u7"), workspace.Root);
        Assert.Equal(Path.Combine(workspace.Root, "device.bin"), workspace.CredentialFile);
    }

    [Fact]
    public void RejectsNonPositiveUserId()
        => Assert.Throws<ArgumentOutOfRangeException>(() => new LocalPaths(SiteKey.Dev).UserDir(0));
}
