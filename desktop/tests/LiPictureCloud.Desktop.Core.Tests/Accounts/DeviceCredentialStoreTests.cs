using System.Text;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Tests.Accounts;

public class DeviceCredentialStoreTests : IDisposable
{
    private readonly DirectoryInfo temp = Directory.CreateTempSubdirectory();
    private readonly DeviceCredential credential = new(5, Guid.NewGuid().ToString("N"), 7);
    private readonly LocalPaths paths;
    private readonly DeviceCredentialStore store;

    public DeviceCredentialStoreTests()
    {
        paths = new LocalPaths(SiteKey.Test, temp.FullName);
        store = new DeviceCredentialStore(paths);
    }

    [Fact]
    public void RoundTrip()
    {
        store.Save(7, credential);
        Assert.Equal(credential, store.Load(7));
        Assert.DoesNotContain(credential.Token, credential.ToString());
    }

    [Fact]
    public void FileIsNotPlaintext()
    {
        store.Save(7, credential);
        var bytes = File.ReadAllBytes(new AccountWorkspace(paths, 7).CredentialFile);
        Assert.False(bytes.AsSpan().IndexOf(Encoding.UTF8.GetBytes(credential.Token)) >= 0);
    }

    [Fact]
    public void OtherUserCannotLoad()
    {
        store.Save(7, credential);
        Directory.CreateDirectory(paths.UserDir(8));
        File.Copy(new AccountWorkspace(paths, 7).CredentialFile, new AccountWorkspace(paths, 8).CredentialFile);
        Assert.Null(store.Load(8));
    }

    [Fact]
    public void DeleteRemovesFile()
    {
        store.Save(7, credential);
        store.Delete(7);
        Assert.Null(store.Load(7));
    }

    [Fact]
    public void RejectsWrongOwner() => Assert.Throws<ArgumentException>(() => store.Save(8, credential));

    public void Dispose() => temp.Delete(true);
}
