using System.Security.Cryptography;
using System.Text;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class RootUnavailableException : IOException;

public sealed class FolderScanner(string directory, LocalIndex index,
    Func<string, CancellationToken, Task<string>>? hash = null)
{
    private readonly string root = Path.TrimEndingDirectorySeparator(Path.GetFullPath(directory));
    private readonly StabilityGate gate = new();

    public async Task ScanAsync(CancellationToken token = default)
    {
        EnsureAvailable();
        var round = index.StartScan();
        try
        {
            await Parallel.ForEachAsync(ImageFiles.Enumerate(root),
                new ParallelOptions { MaxDegreeOfParallelism = 32, CancellationToken = token },
                (path, ct) => new ValueTask(IndexAsync(path, round, ct)));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            throw new RootUnavailableException();
        }
        token.ThrowIfCancellationRequested();
        EnsureAvailable();
        index.FinishScan(round);
    }

    private void EnsureAvailable()
    {
        if (!ImageFiles.SafeRoot(root)) throw new RootUnavailableException();
        try { _ = Directory.EnumerateFileSystemEntries(root).Any(); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        { throw new RootUnavailableException(); }
    }

    public Task UpdateAsync(string path, CancellationToken token = default)
    {
        EnsureAvailable();
        return IndexAsync(path, index.ScanRound, token);
    }

    private async Task IndexAsync(string path, long round, CancellationToken token)
    {
        if (!ImageFiles.Inside(root, path) || !ImageFiles.IsImage(path)) return;
        string relative = Path.GetRelativePath(root, path);
        if (!ImageFiles.CanRead(root, path)) { index.RemovePath(relative); return; }
        try
        {
            var file = new FileInfo(path);
            if (index.Touch(relative, file.Length, file.LastWriteTimeUtc.Ticks, round)) return;
            if (file.Length <= ImageFiles.MaxSize && !await gate.WaitAsync(path, token)) return;
            if (!ImageFiles.CanRead(root, path)) return;
            file.Refresh();
            long size = file.Length, time = file.LastWriteTimeUtc.Ticks;
            if (size > ImageFiles.MaxSize)
            {
                // Local-only key. Oversized files have no content digest and must never enter lookup.
                var key = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{relative}|{size}|{time}")));
                index.Record(relative, size, time, "oversize:" + key, round, "TOO_LARGE");
                return;
            }
            var digest = await (hash ?? FileHasher.HashAsync)(path, token);
            file.Refresh();
            if (file.Exists && file.Length == size && file.LastWriteTimeUtc.Ticks == time)
                index.Record(relative, size, time, digest, round);
        }
        catch (Exception ex) when (ex is FileNotFoundException or DirectoryNotFoundException or UnauthorizedAccessException)
        { index.RemovePath(relative); }
        catch (IOException ex) when (ex.HResult == unchecked((int)0x80070020)) { }
    }
}
