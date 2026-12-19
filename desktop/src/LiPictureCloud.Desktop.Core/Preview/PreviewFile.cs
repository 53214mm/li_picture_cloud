using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using LiPictureCloud.Desktop.Core.Ingest;
using Microsoft.Win32.SafeHandles;

namespace LiPictureCloud.Desktop.Core.Preview;

internal static class PreviewFile
{
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
    private static extern uint GetFinalPathNameByHandle(SafeFileHandle handle,StringBuilder path,uint capacity,uint flags);

    internal static bool MatchesHandle(FileStream file,string path)
    {
        var final = new StringBuilder(32768);
        uint length = GetFinalPathNameByHandle(file.SafeFileHandle,final,(uint)final.Capacity,0);
        if (length == 0 || length >= final.Capacity) return false;
        string actual = final.ToString();
        if (actual.StartsWith(@"\\?\UNC\",StringComparison.OrdinalIgnoreCase)) actual = @"\\"+actual[8..];
        else if (actual.StartsWith(@"\\?\")) actual = actual[4..];
        return actual.Equals(path,StringComparison.OrdinalIgnoreCase);
    }

    internal static async Task<(byte[]? Bytes,bool Changed)> ReadAsync(PreviewSource source,LocalCopy copy,string hash,CancellationToken token)
    {
        var name = copy.Relative;
        if (Path.IsPathRooted(name) || name.Contains(':') || name.Split('\\','/').Contains("..")) return default;
        string path = Path.GetFullPath(name,source.Root);
        if (!ImageFiles.CanRead(source.Root,path)) return default;
        using var file = new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read,65536,true);
        if (!MatchesHandle(file,path) || !ImageFiles.CanRead(source.Root,path)) return default;
        long length = file.Length;
        if (length != copy.Size || length is <= 0 or > ImageFiles.MaxSize)
        {
            source.Changed(name,hash);
            return (null,true);
        }
        byte[] bytes = new byte[length];
        await file.ReadExactlyAsync(bytes,token);
        if (Convert.ToHexStringLower(SHA256.HashData(bytes)) == hash) return (bytes,false);
        source.Changed(name,hash);
        return (null,true);
    }
}
