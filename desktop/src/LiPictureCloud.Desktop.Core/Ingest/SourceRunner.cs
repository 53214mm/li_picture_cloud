using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Preview;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class SourceRunner(LocalPaths paths, DeviceCredential credential, IDeviceClient client,
    IImagePreparer preparer, TimeSpan? rootCheck = null, Func<long>? clock = null,
    TimeSpan? meInterval = null) : IAsyncDisposable, ISourceControl
{
    private readonly TimeSpan verifyInterval = meInterval ?? TimeSpan.FromMinutes(10);
    private int revoked;
    public long? SourceId { get; private set; }
    private readonly TimeSpan rootInterval = rootCheck ?? TimeSpan.FromSeconds(30);
    private readonly Func<long> now = clock ?? (() => DateTimeOffset.UtcNow.ToUnixTimeSeconds());
    public void RequestScan() => watcher?.RequestScan();
    private bool Available() => FolderRules.Allowed(Root!, Directory.GetParent(paths.Root)!.FullName);
    private readonly CancellationTokenSource lifetime = new();
    private LocalIndex? db;
    private FolderWatcher? watcher;
    private IngestWorker? worker;
    private Task? loop;
    private volatile bool refresh;
    private volatile string? status;
    public string? Status => status;
    public string? Root { get; private set; }
    public bool Scanning { get; private set; }
    public bool MassMissing { get; private set; }
    public bool Stopped => lifetime.IsCancellationRequested;
    public bool OcrUnavailable => worker?.OcrUnavailable == true;
    public long QuotaUntil => worker?.QuotaUntil ?? 0;
    public IndexCounts Counts => db?.Counts() ?? new(0, 0, 0);
    public event Action? Changed;
    public event Action? DeviceRevoked;

    public FailureList ListFailures()
    {
        if (db is not { } index || Stopped || refresh) throw new BridgeError("SOURCE_NOT_ACTIVE");
        try
        {
            var list = index.ListFailures();
            if (db == index && !Stopped && !refresh) return list;
        }
        catch (InvalidOperationException) when (db != index || Stopped || refresh) { }
        throw new BridgeError("SOURCE_NOT_ACTIVE");
    }

    public int RetryFailed() => db?.RetryFailed() ?? 0;
    private volatile PreviewSource? preview;
    public PreviewSource? Preview => !Stopped && !refresh && status is "ACTIVE" or "PAUSED" or "UNAVAILABLE"
        ? preview : null;
    private void InvalidatePreview()
    {
        var old = preview;
        preview?.Invalidate();
        preview = null;
        if (old != null) Notify();
    }
    private void RefreshSource()
    {
        InvalidatePreview();
        refresh = true;
    }
    public void Stop()
    {
        InvalidatePreview();
        lifetime.Cancel();
    }
    public void Pause() => ApplyIntent("PAUSED");
    public void Resume() => ApplyIntent("ACTIVE");

    private void ApplyIntent(string value)
    {
        if (status == "UNAVAILABLE") db?.SetMeta("statusBeforeUnavailable", value);
        else SetStatus(value);
    }

    private void SetStatus(string value)
    {
        status = value;
        if (value == "ACTIVE") worker?.Resume();
        else worker?.Pause();
        db?.SetMeta("sourceStatus", value);
        Changed?.Invoke();
    }

    public async Task StartAsync()
    {
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        loop = Task.Run(() => RunAsync(started, lifetime.Token));
        await started.Task;
    }

    private void Revoke()
    {
        if (Interlocked.Exchange(ref revoked, 1) != 0) return;
        Stop();
        Notify();
        DeviceRevoked?.Invoke();
    }

    private void ClearSource()
    {
        InvalidatePreview();
        status = null;
        Root = null;
        SourceId = null;
        MassMissing = false;
        worker = null;
        var previous = db;
        db = null;
        previous?.Dispose();
        new AccountWorkspace(paths, credential.BoundUserId).ClearIndex();
        Notify();
    }

    private async Task MonitorAsync(CancellationTokenSource cycle)
    {
        var token = cycle.Token;
        while (!token.IsCancellationRequested)
        {
            await Task.Delay(verifyInterval, token);
            try
            {
                var before = status;
                var me = await client.GetMeAsync(credential.Token, token);
                token.ThrowIfCancellationRequested();
                if (me.DeviceId != credential.DeviceId || me.BoundUserId != credential.BoundUserId)
                { Revoke(); return; }
                if (me.Source == null || me.Source.Id != SourceId)
                {
                    RefreshSource();
                    cycle.Cancel();
                    return;
                }
                if (before != status || me.Source.Status == status) continue;
                if (status is "ACTIVE" or "PAUSED" && me.Source.Status is "ACTIVE" or "PAUSED")
                    SetStatus(me.Source.Status);
                else
                {
                    RefreshSource();
                    cycle.Cancel();
                    return;
                }
            }
            catch (PlatformApiException e) when (e.DeviceRejected)
            { Revoke(); return; }
            catch (Exception e) when (Transient(e)) { }
        }
    }

    private async Task MonitorCycleAsync(Func<CancellationToken,Task> action, CancellationToken lifetimeToken)
    {
        using var cycle = CancellationTokenSource.CreateLinkedTokenSource(lifetimeToken);
        var monitor = MonitorAsync(cycle);
        try { await action(cycle.Token); }
        catch (OperationCanceledException) when (refresh && !lifetimeToken.IsCancellationRequested) { }
        finally
        {
            cycle.Cancel();
            try { await monitor; }
            catch (OperationCanceledException) when (cycle.IsCancellationRequested) { }
        }
    }

    private async Task RunAsync(TaskCompletionSource started, CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                try
                {
                    var me = await client.GetMeAsync(credential.Token, token);
                    token.ThrowIfCancellationRequested();
                    if (me.DeviceId != credential.DeviceId || me.BoundUserId != credential.BoundUserId)
                    { Revoke(); return; }
                    if (me.Source == null)
                    {
                        ClearSource();
                        started.TrySetResult();
                        await Task.Delay(verifyInterval, token);
                        continue;
                    }
                    if (me.Source is not { Status: "ACTIVE" or "PAUSED" or "UNAVAILABLE", Id: > 0 } source)
                        throw new InvalidDataException();
                    var userDir = paths.UserDir(credential.BoundUserId);
                    db ??= new LocalIndex(userDir);
                    if (db.Meta("sourceId") is string stored && stored != source.Id.ToString(System.Globalization.CultureInfo.InvariantCulture))
                    {
                        ClearSource();
                        db = new LocalIndex(userDir);
                    }
                    InvalidatePreview();
                    SourceId = source.Id;
                    Root = Path.TrimEndingDirectorySeparator(Path.GetFullPath(source.FolderPath));
                    db.SetSource(source.Id, Root, source.Status);
                    status = source.Status;
                    preview = new(credential,source.Id,Root,db,path => watcher?.Queue(path));
                    Notify();
                    refresh = false;
                    try
                    {
                        if (status == "UNAVAILABLE" || !Available()) throw new RootUnavailableException();
                        try { watcher = new FolderWatcher(Root); }
                        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException)
                        { throw new RootUnavailableException(); }
                        worker = new(db, Root, credential.Token, client, preparer);
                        if (status != "ACTIVE") worker.Pause();
                        worker.DeviceRevoked += Revoke;
                        worker.SourceInactive += RefreshSource;
                        worker.FileChanged += _ => RequestScan();
                        var scanner = new FolderScanner(Root, db, clock: now, log: new(paths.Logs));
                        await MonitorCycleAsync(ct => PumpAsync(scanner, started, ct), token);
                    }
                    catch (RootUnavailableException)
                    {
                        watcher?.Dispose();
                        watcher = null;
                        await MonitorCycleAsync(ct => WaitForRootAsync(started, ct), token);
                    }
                    continue;
                }
                catch (PlatformApiException e) when (e.DeviceRejected)
                { Revoke(); return; }
                catch (Exception e) when (Transient(e)) { }
                finally
                {
                    watcher?.Dispose();
                    watcher = null;
                    started.TrySetResult();
                }
                await Task.Delay(TimeSpan.FromSeconds(15), token);
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
        catch (Exception)
        {
            SetFaulted();
        }
        finally { started.TrySetResult(); }
    }

    private async Task WaitForRootAsync(TaskCompletionSource started, CancellationToken token)
    {
        bool report = status != "UNAVAILABLE";
        if (status is "PAUSED" or "ACTIVE") db!.SetMeta("statusBeforeUnavailable", status);
        SetStatus("UNAVAILABLE");
        started.TrySetResult();
        using var cycle = CancellationTokenSource.CreateLinkedTokenSource(token);
        var deletes = DeleteLoopAsync(cycle.Token);
        try
        {
            while (!token.IsCancellationRequested && !refresh && !deletes.IsCompleted)
            {
                try
                {
                    if (report)
                    {
                        await client.PatchSourceAsync(credential.Token, "UNAVAILABLE", token);
                        report = false;
                    }
                    else if (Available())
                    {
                        string restore = db!.Meta("statusBeforeUnavailable") == "PAUSED" ? "PAUSED" : "ACTIVE";
                        await client.PatchSourceAsync(credential.Token, restore, token);
                        db.RemoveMeta("statusBeforeUnavailable");
                        return;
                    }
                }
                catch (PlatformApiException e) when (e.DeviceRejected) { throw; }
                catch (Exception e) when (Transient(e)) { }
                await Task.WhenAny(deletes,Task.Delay(rootInterval, token));
            }
        }
        finally
        {
            cycle.Cancel();
            try { await deletes; }
            catch (OperationCanceledException) when (cycle.IsCancellationRequested) { }
        }
    }

    private static bool Transient(Exception e) => e is HttpRequestException or PlatformApiException or
        OperationCanceledException or TimeoutException or InvalidDataException or IOException;

    private void SetFaulted()
    {
        status = "UNAVAILABLE";
        Changed?.Invoke();
    }

    private async Task DeleteLoopAsync(CancellationToken token)
    {
        var deletions = new DeletionWorker(db!, paths, credential, client);
        deletions.DeviceRevoked += Revoke;
        deletions.SourceInactive += RefreshSource;
        using var wake = new SemaphoreSlim(0, 1);
        void Signal()
        {
            try { wake.Release(); }
            catch (SemaphoreFullException) { }
            catch (ObjectDisposedException) { }
        }
        db!.Changed += Signal;
        try
        {
            while (!refresh && !token.IsCancellationRequested)
                if (!await deletions.StepAsync(token) && !refresh)
                    await wake.WaitAsync(TimeSpan.FromSeconds(5), token);
        }
        finally { db.Changed -= Signal; }
    }

    private async Task PumpAsync(FolderScanner scanner, TaskCompletionSource started, CancellationToken token)
    {
        db!.Changed += Notify;
        using var cycle = CancellationTokenSource.CreateLinkedTokenSource(token);
        Task<bool[]>? uploads = null;
        var deletes = DeleteLoopAsync(cycle.Token);
        try
        {
            await ScanAsync(scanner, token);
            started.TrySetResult();
            var changes = watcher!.NextAsync(cycle.Token);
            var checkRoot = Task.Delay(rootInterval, cycle.Token);
            while (!token.IsCancellationRequested && !refresh && !deletes.IsCompleted)
            {
                if (checkRoot.IsCompleted)
                {
                    if (!Available()) throw new RootUnavailableException();
                    checkRoot = Task.Delay(rootInterval, cycle.Token);
                }
                if (changes.IsCompleted)
                {
                    if (await changes is { } pathsChanged)
                    {
                        await Parallel.ForEachAsync(pathsChanged, token, async (path, ct) =>
                        {
                            if (await scanner.UpdateAsync(path, ct)) watcher.RequestScan();
                        });
                        ScheduleConfirmation();
                    }
                    else
                    {
                        // Don't race lookup against a claim. Incremental events can run during uploads.
                        if (uploads != null) await uploads;
                        uploads = null;
                        await ScanAsync(scanner, token);
                    }
                    changes = watcher.NextAsync(cycle.Token);
                }

                uploads ??= Task.WhenAll(worker!.StepAsync(cycle.Token), worker.StepAsync(cycle.Token));
                if (await Task.WhenAny(uploads, changes, checkRoot, deletes) != uploads) continue;
                var worked = await uploads;
                uploads = null;
                if (worked.Any(x => x) && (db.HasUntrackedReady || db.HasUncertainOrphans)) watcher.RequestScan();
                if (!worked.Any(x => x)) await Task.WhenAny(changes, checkRoot, Task.Delay(500, token));
            }
        }
        finally
        {
            db.Changed -= Notify;
            cycle.Cancel();
            try { await Task.WhenAll(deletes, uploads ?? Task.CompletedTask); }
            catch (OperationCanceledException) when (cycle.IsCancellationRequested) { }
        }
    }

    private void Notify() => Changed?.Invoke();

    private void ScheduleConfirmation()
    {
        long time = now();
        long? due = db!.HeldUntil;
        if (due == null)
            due = db.ConfirmationDeadline is long deadline ? Math.Min(deadline, time + 31) : db.NextConfirmation;
        if (due is long next)
            watcher!.RequestScanAfter(TimeSpan.FromSeconds(Math.Max(1, next - time)));
    }

    private async Task ScanAsync(FolderScanner scanner, CancellationToken token)
    {
        Scanning = true;
        Notify();
        try
        {
            MassMissing = await scanner.ScanAndConfirmAsync(token) == ScanOutcome.Held;
            await StartupReconcile.RunAsync(db!, client, credential.Token, token);
            if (db!.HasUntrackedReady) RequestScan();
            ScheduleConfirmation();
        }
        finally { Scanning = false; Notify(); }
    }

    public async ValueTask DisposeAsync()
    {
        Stop();
        if (loop != null) await loop;
        db?.Dispose();
        lifetime.Dispose();
    }
}
