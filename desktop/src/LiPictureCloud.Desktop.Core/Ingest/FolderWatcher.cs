using System.Threading.Channels;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class FolderWatcher : IDisposable
{
    private readonly FileSystemWatcher watcher;
    private readonly Timer periodic;
    private readonly Channel<string?> events = Channel.CreateBounded<string?>(8192);
    private int overflow;

    private readonly TimeProvider time;
    private readonly ITimer scheduled;
    private readonly object sync = new();
    private DateTimeOffset? due;

    public FolderWatcher(string root, TimeProvider? clock = null)
    {
        watcher = new(root)
        {
            IncludeSubdirectories = true, InternalBufferSize = 65536,
            NotifyFilter = NotifyFilters.FileName | NotifyFilters.DirectoryName | NotifyFilters.LastWrite | NotifyFilters.Size
        };
        watcher.Created += Changed;
        watcher.Changed += Changed;
        watcher.Deleted += Changed;
        watcher.Renamed += (_, e) => { Queue(e.OldFullPath); Queue(e.FullPath); };
        watcher.Error += (_, _) => RequestScan();
        watcher.EnableRaisingEvents = true;
        periodic = new(_ => RequestScan(), null, TimeSpan.FromMinutes(30), TimeSpan.FromMinutes(30));
        time = clock ?? TimeProvider.System;
        scheduled = time.CreateTimer(_ =>
        {
            lock (sync) due = null;
            RequestScan();
        }, null, Timeout.InfiniteTimeSpan, Timeout.InfiniteTimeSpan);
    }

    public void RequestScanAfter(TimeSpan delay)
    {
        lock (sync)
        {
            var next = time.GetUtcNow()+delay;
            if (due <= next) return;
            due = next;
            scheduled.Change(delay,Timeout.InfiniteTimeSpan);
        }
    }

    private void Changed(object sender, FileSystemEventArgs e) => Queue(e.FullPath);
    internal void Queue(string path)
    {
        if (!events.Writer.TryWrite(path)) RequestScan();
    }

    public void RequestScan()
    {
        Interlocked.Exchange(ref overflow, 1);
        events.Writer.TryWrite(null);
    }

    // A null batch requests a complete walk, including moved directories and removed descendants.
    public async Task<HashSet<string>?> NextAsync(CancellationToken token)
    {
        if (!await events.Reader.WaitToReadAsync(token)) throw new OperationCanceledException();
        await Task.Delay(500, token);
        HashSet<string> batch = new(StringComparer.OrdinalIgnoreCase);
        bool full = false;
        while (events.Reader.TryRead(out var item))
        {
            if (item == null || !ImageFiles.IsImage(item)) full = true;
            else batch.Add(item);
        }
        return Interlocked.Exchange(ref overflow, 0) != 0 || full ? null : batch;
    }

    public void Dispose()
    {
        periodic.Dispose();
        scheduled.Dispose();
        watcher.Dispose();
        events.Writer.TryComplete();
    }
}
