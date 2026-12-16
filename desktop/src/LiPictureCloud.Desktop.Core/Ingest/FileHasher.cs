using System.Security.Cryptography;

namespace LiPictureCloud.Desktop.Core.Ingest;

public static class FileHasher
{
    public static FileStream Open(string path) => new(path, FileMode.Open, FileAccess.Read,
        FileShare.ReadWrite | FileShare.Delete, 81920, FileOptions.SequentialScan);

    public static async Task<string> HashAsync(string path, CancellationToken token = default)
    {
        using var stream = Open(path);
        return Convert.ToHexStringLower(await SHA256.HashDataAsync(stream, token));
    }
}
