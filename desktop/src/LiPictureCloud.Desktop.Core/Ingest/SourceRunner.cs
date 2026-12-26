using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Preview;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class SourceRunner(LocalPaths paths, DeviceCredential credential, IDeviceClient client,
    IImagePreparer preparer, TimeSpan? rootCheck = null, Func<long>? clock = null,
    TimeSpan? meInterval = null, Func<long?>? verifiedGeneration = null) : IAsyncDisposable, ISourceControl
{
    private static readonly TimeSpan VerificationRetry = TimeSpan.FromSeconds(15);
    private readonly TimeSpan verifyInterval = meInterval ?? TimeSpan.FromMinutes(10);
    private readonly SemaphoreSlim verifyNow = new(0, 1), retryRootNow = new(0, 1);
    private readonly object verificationGate = new();
    private long verificationVersion;
    private bool suspendingPreview;
    private bool checkPending;
    private long? retryAt;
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
    // A manual check invalidates even reads already queued for the previous capability.
    public void RequestVerify() => InvalidatePreview(requestCheck: true);

    private void InvalidatePreview(bool requestCheck = false)
    {
        PreviewSource? old;
        lock (verificationGate)
        {
            if (requestCheck && Stopped) return;
            old = preview;
            preview = null;
            if (requestCheck)
            {
                verificationVersion++;
                if (suspendingPreview) return; // The first caller will wake the latest request.
                suspendingPreview = true;
            }
        }
        if (!requestCheck)
        {
            old?.Invalidate();
            if (old != null) Notify();
            return;
        }

        // The old capability is already detached. Publish the pause before waiting for a
        // delivery to finish. Neither callbacks nor the delivery lock belong under verificationGate.
        try { if (old != null) Notify(); }
        finally
        {
            old?.Invalidate();
            WakeVerification();
        }
    }

    private void WakeVerification()
    {
        lock (verificationGate)
        {
            suspendingPreview = false;
            if (Stopped) return;
            checkPending = true;
            if (verifyNow.CurrentCount == 0) verifyNow.Release();
            if (status == "UNAVAILABLE" && retryRootNow.CurrentCount == 0) retryRootNow.Release();
        }
    }

    private (long Version, long? Account) BeginCheck()
    {
        lock (verificationGate)
        {
            // A restart or a timer may already be starting the GET requested by the page.
            verifyNow.Wait(0);
            return (verificationVersion, verifiedGeneration?.Invoke());
        }
    }

    private async Task<DeviceInfo> ReadDeviceAsync(long version, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        bool received = false;
        try
        {
            // A cancelled monitor must not wait for, or consume, a late transport response.
            var me = await client.GetMeAsync(credential.Token, token).WaitAsync(token);
            received = true;
            return me;
        }
        finally
        {
            lock (verificationGate)
            {
                if (!token.IsCancellationRequested && version == verificationVersion)
                {
                    // Retain the deadline across a change of monitor, never across a fresh success.
                    retryAt = !received && preview == null && (checkPending || retryAt.HasValue)
                        ? Environment.TickCount64 + (long)VerificationRetry.TotalMilliseconds : null;
                    checkPending = false;
                }
            }
        }
    }

    private void RestorePreview((long Version, long? Account) check)
    {
        lock (verificationGate)
        {
            if (Stopped || refresh || suspendingPreview || preview != null || verificationVersion != check.Version ||
                db == null || SourceId is not long id || Root == null) return;
            if (check.Version != 0 && verifiedGeneration != null &&
                (check.Account == null || check.Account != verifiedGeneration())) return;
            preview = new(credential, id, Root, db, path => watcher?.Queue(path));
        }
        Notify();
    }

    private void RefreshSource()
    {
        refresh = true;
        InvalidatePreview();
    }
    public void Stop()
    {
        lifetime.Cancel();
        InvalidatePreview();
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
        if (Stopped || Interlocked.Exchange(ref revoked, 1) != 0) return;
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
            var delay = retryAt is long due
                ? TimeSpan.FromMilliseconds(Math.Max(0, due - Environment.TickCount64))
                : verifyInterval;
            await verifyNow.WaitAsync(delay, token);
            try
            {
                token.ThrowIfCancellationRequested();
                var before = status;
                var check = BeginCheck();
                var me = await ReadDeviceAsync(check.Version, token);
                token.ThrowIfCancellationRequested();
                if (me.DeviceId != credential.DeviceId || me.BoundUserId != credential.BoundUserId)
                { Revoke(); return; }
                if (check.Version != Volatile.Read(ref verificationVersion)) continue;
                if (me.Source == null || me.Source.Id != SourceId)
                {
                    RefreshSource();
                    cycle.Cancel();
                    return;
                }
                if (before == status && me.Source.Status != status)
                {
                    if (status is "ACTIVE" or "PAUSED" && me.Source.Status is "ACTIVE" or "PAUSED")
                        SetStatus(me.Source.Status);
                    else
                    {
                        RefreshSource();
                        cycle.Cancel();
                        return;
                    }
                }
                RestorePreview(check);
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
                    var check = BeginCheck();
                    var me = await ReadDeviceAsync(check.Version, token);
                    token.ThrowIfCancellationRequested();
                    if (me.DeviceId != credential.DeviceId || me.BoundUserId != credential.BoundUserId)
                    { Revoke(); return; }
                    if (check.Version != Volatile.Read(ref verificationVersion)) continue;
                    if (me.Source == null)
                    {
                        ClearSource();
                        started.TrySetResult();
                        await verifyNow.WaitAsync(verifyInterval, token);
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
                    refresh = false;
                    RestorePreview(check);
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
                await verifyNow.WaitAsync(VerificationRetry, token);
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
        // Entering this loop cancels the previous monitor, possibly mid-way through an explicit GET.
        lock (verificationGate)
            if (checkPending && !Stopped && verifyNow.CurrentCount == 0) verifyNow.Release();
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
                        token.ThrowIfCancellationRequested();
                        db.RemoveMeta("statusBeforeUnavailable");
                        return;
                    }
                }
                catch (PlatformApiException e) when (e.DeviceRejected) { throw; }
                catch (Exception e) when (Transient(e)) { }
                await Task.WhenAny(deletes, retryRootNow.WaitAsync(rootInterval, cycle.Token));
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
        lock (verificationGate)
        {
            verifyNow.Dispose();
            retryRootNow.Dispose();
        }
        lifetime.Dispose();
    }
}
