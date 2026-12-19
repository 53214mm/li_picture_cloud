using LiPictureCloud.Desktop.Core.Ingest;
using System.Security.Cryptography;

namespace LiPictureCloud.Desktop.Core.Preview;

internal static class ThumbnailCache
{
    private const int MaxBytes = 4 << 20;

    internal static byte[]? Read(string file,string? digest)
    {
        if (digest == null) return null;
        try
        {
            string directory = Path.GetDirectoryName(file)!;
            if (!ImageFiles.CanRead(directory,file)) return null;
            using var input = File.OpenRead(file);
            if (!PreviewFile.MatchesHandle(input,file) || input.Length is <= 0 or > MaxBytes) return null;
            var bytes = new byte[input.Length];
            input.ReadExactly(bytes);
            return Convert.ToHexStringLower(SHA256.HashData(bytes)) == digest ? bytes : null;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return null; }
    }

    // Called under the source and index gates. Never create missing account directories.
    internal static string? Publish(string file,byte[] bytes,Func<bool> current)
    {
        if (bytes.Length is <= 0 or > MaxBytes) return null;
        string directory = Path.GetDirectoryName(file)!;
        string temp = Path.Combine(directory,Path.GetRandomFileName());
        bool created = false;
        try
        {
            if (!ImageFiles.SafeRoot(Path.GetDirectoryName(directory)!)) return null;
            Directory.CreateDirectory(directory);
            if (!ImageFiles.SafeRoot(directory)) return null;
            using (var output = new FileStream(temp,FileMode.CreateNew,FileAccess.Write,FileShare.None))
            {
                if (!PreviewFile.MatchesHandle(output,temp)) return null;
                created = true;
                output.Write(bytes);
            }
            if (!current() || !ImageFiles.SafeRoot(directory) ||
                (File.GetAttributes(temp) & FileAttributes.ReparsePoint) != 0 ||
                (File.Exists(file) && !ImageFiles.CanRead(directory,file))) return null;
            File.Move(temp,file,true);
            created = false;
            return Convert.ToHexStringLower(SHA256.HashData(bytes));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return null; }
        finally
        {
            if (created && ImageFiles.SafeRoot(directory)) File.Delete(temp);
        }
    }
}
