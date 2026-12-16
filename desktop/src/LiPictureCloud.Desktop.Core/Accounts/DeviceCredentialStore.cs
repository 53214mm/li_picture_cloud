using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Diagnostics;

namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed class DeviceCredentialStore(LocalPaths paths)
{
    private readonly DesktopLog log = new(paths.Logs);

    private static byte[] Entropy(long userId) =>
        Encoding.UTF8.GetBytes(FormattableString.Invariant($"LiPictureCloud.Device.v1:{userId}"));

    public void Save(long userId, DeviceCredential credential)
    {
        if (credential.BoundUserId != userId || credential.DeviceId <= 0 || string.IsNullOrWhiteSpace(credential.Token))
            throw new ArgumentException("Invalid device credential");
        var workspace = new AccountWorkspace(paths, userId);
        Directory.CreateDirectory(workspace.Root);
        var data = JsonSerializer.SerializeToUtf8Bytes(credential);
        string temp = workspace.CredentialFile + ".tmp";
        try
        {
            File.WriteAllBytes(temp, ProtectedData.Protect(data, Entropy(userId), DataProtectionScope.CurrentUser));
            File.Move(temp, workspace.CredentialFile, true);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(data);
            File.Delete(temp);
        }
    }

    public DeviceCredential? Load(long userId)
    {
        string file = new AccountWorkspace(paths, userId).CredentialFile;
        if (!File.Exists(file)) return null;
        try
        {
            byte[] data = ProtectedData.Unprotect(File.ReadAllBytes(file), Entropy(userId), DataProtectionScope.CurrentUser);
            try
            {
                var credential = JsonSerializer.Deserialize<DeviceCredential>(data);
                return credential?.BoundUserId == userId && credential.DeviceId > 0 &&
                    !string.IsNullOrWhiteSpace(credential.Token) ? credential : null;
            }
            finally { CryptographicOperations.ZeroMemory(data); }
        }
        catch (Exception ex) when (ex is CryptographicException or JsonException or IOException or UnauthorizedAccessException)
        {
            log.Failure(DesktopEvent.CredentialReadFailed, ex);
            return null;
        }
    }

    public void Delete(long userId) => File.Delete(new AccountWorkspace(paths, userId).CredentialFile);
}
