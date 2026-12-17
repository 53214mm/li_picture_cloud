using System.Security.Cryptography;
using System.Text;
using LiPictureCloud.Desktop.Core.Diagnostics;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class RootUnavailableException : IOException;

public sealed class FolderScanner(string directory, LocalIndex index,
    Func<string, CancellationToken, Task<string>>? hash = null, Func<long>? clock = null,
    Func<int, CancellationToken, Task>? delay = null, DesktopLog? log = null)
{
    private readonly string root = Path.TrimEndingDirectorySeparator(Path.GetFullPath(directory));
    private readonly StabilityGate gate = new(delay);
    private readonly Func<long> now = clock ?? (() => DateTimeOffset.UtcNow.ToUnixTimeSeconds());

    private int unreadable;
    public bool ConfirmationDeferred { get; private set; }

    public async Task<ScanOutcome> ScanAndConfirmAsync(CancellationToken token = default)
    {
        long started = now();
        var outcome = await ScanAsync(token);
        ConfirmationDeferred = false;
        if (outcome != ScanOutcome.Removed) return outcome;

        long finished = now();
        index.MarkMissing(finished);
        long? deadline = index.ConfirmationDeadline;
        // Only a due deletion can start the shared grace period. New scans must not renew it.
        bool blocked = unreadable != 0 && index.NextConfirmation <= started + 1;
        if (blocked && (deadline == null || finished < deadline))
        {
            if (deadline == null) index.BeginConfirmationDeferral(finished);
            ConfirmationDeferred = true;
            return outcome;
        }

        int confirmed = index.ConfirmMissing(started);
        if (deadline != null) index.ClearConfirmationDeferral();
        if (blocked && confirmed > 0) log?.ConfirmationDeferralExpired(confirmed);
        return outcome;
    }

    public async Task<ScanOutcome> ScanAsync(CancellationToken token = default)
    {
        EnsureAvailable();
        var round = index.StartScan();
        unreadable = 0;
        bool confirming = index.NextConfirmation <= now() + 1;
        try
        {
            await Parallel.ForEachAsync(ImageFiles.Enumerate(root),
                new ParallelOptions { MaxDegreeOfParallelism = 32, CancellationToken = token },
                async (path, ct) =>
                {
                    await IndexAsync(path, round, ct);
                    // A newly restored copy may still be locked. Its hash is not yet known.
                    if (confirming && index.FileHash(Path.GetRelativePath(root,path)) == null &&
                        ImageFiles.Inspect(root,path) != ImageFiles.Access.Missing)
                        Interlocked.Exchange(ref unreadable, 1);
                });
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            throw new RootUnavailableException();
        }
        // Enumeration skips inaccessible subfolders. Verify each previously indexed path separately.
        foreach (string old in index.Unseen(round))
        {
            token.ThrowIfCancellationRequested();
            if (ImageFiles.Inspect(root,Path.Combine(root,old)) != ImageFiles.Access.Missing)
                index.Seen(old,round);
        }
        token.ThrowIfCancellationRequested();
        EnsureAvailable();
        return index.FinishScan(round,now());
    }

    private void EnsureAvailable()
    {
        if (!ImageFiles.SafeRoot(root)) throw new RootUnavailableException();
        try { _ = Directory.EnumerateFileSystemEntries(root).Any(); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        { throw new RootUnavailableException(); }
    }

    // True requests a full scan. Do not consume a burst of missing paths ahead of the mass-loss check.
    public async Task<bool> UpdateAsync(string path, CancellationToken token = default)
    {
        EnsureAvailable();
        if (!ImageFiles.Inside(root,path) || !ImageFiles.IsImage(path)) return false;
        if (ImageFiles.Inspect(root,path) == ImageFiles.Access.Missing)
        {
            EnsureAvailable();
            if (index.FileCount >= 20) return true;
            index.RemovePath(Path.GetRelativePath(root,path));
        }
        else await IndexAsync(path, index.ScanRound, token);
        EnsureAvailable();
        index.MarkMissing(now());
        return index.HasUncertainOrphans;
    }

    private async Task IndexAsync(string path, long round, CancellationToken token)
    {
        if (!ImageFiles.Inside(root, path) || !ImageFiles.IsImage(path)) return;
        string relative = Path.GetRelativePath(root, path);
        if (!ImageFiles.CanRead(root, path)) return;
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
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // Only the final existence check of a completed scan can drop the old path.
            if (ImageFiles.Inspect(root,path) != ImageFiles.Access.Missing) index.Seen(relative,round);
        }
    }
}
