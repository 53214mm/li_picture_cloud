using System.Net;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

internal sealed class FakeDevice : IDeviceClient, IImagePreparer
{
    public Func<long,CancellationToken,Task> Delete = (_,_) => Task.CompletedTask;
    public Task DeleteAssetAsync(string token, long id, CancellationToken ct) => Delete(id,ct);
    public Func<IndexedContent, CancellationToken, Task<long>> Upload = (_, _) => Task.FromResult(12L);
    public Func<string, PreparedImage> Prepare = _ => new([1], 4, 5, "");
    public Func<string[], Dictionary<string,long>> Lookup = _ => [];
    public DeviceSource? Source;
    public int Uploads;
    public List<int> Batches = [];
    public List<string> Calls = [];
    public bool Conflict { get; set; }

    public Task<PreparedImage> PrepareAsync(string path, string hash, CancellationToken ct) =>
        Task.FromResult(Prepare(hash));
    public Task<long> UploadAssetAsync(string token, IndexedContent item, PreparedImage image, CancellationToken ct)
    {
        Interlocked.Increment(ref Uploads);
        return Upload(item, ct);
    }
    public Task<Dictionary<string,long>> LookupAsync(string token, string[] hashes, CancellationToken ct)
    {
        Batches.Add(hashes.Length);
        return Task.FromResult(Lookup(hashes));
    }
    public Func<CancellationToken,Task<DeviceInfo>>? Me;
    public Func<CancellationToken,Task>? Remove;
    public Task<DeviceInfo> GetMeAsync(string token, CancellationToken ct) =>
        Me?.Invoke(ct) ?? Task.FromResult(new DeviceInfo(1, "test", 7, Source));
    public Task DeleteSourceAsync(string token,CancellationToken ct)
    {
        Calls.Add("DELETE");
        if (Remove != null) return Remove(ct);
        Source = null;
        return Task.CompletedTask;
    }
    public Task<SourceAuthorization> PutSourceAsync(string token, string path, int count, CancellationToken ct)
    {
        Calls.Add("PUT");
        if (Conflict) throw new PlatformApiException(HttpStatusCode.Conflict, "SOURCE_EXISTS");
        Source = new(3, path, "ACTIVE", 0);
        return Task.FromResult(new SourceAuthorization(3, "ACTIVE", false));
    }
    public Func<string, CancellationToken, Task>? Patching;
    public async Task PatchSourceAsync(string token, string status, CancellationToken ct)
    {
        Calls.Add(status);
        if (Patching != null) await Patching(status, ct);
        if (Source != null) Source = Source with { Status = status };
    }
}

public class IngestWorkerTests : TempFolder, IAsyncLifetime
{
    private readonly FakeDevice api = new();
    private readonly LocalIndex db;
    private readonly IngestWorker worker;
    private long now = 1000;
    public IngestWorkerTests()
    {
        db = new LocalIndex(Root);
        worker = new(db, Root, "test", api, api, () => now);
        Add(1);
    }
    private void Add(int n)
    {
        FileAt(n + ".jpg");
        db.Record(n + ".jpg", 3, n, "h" + n, 1);
    }
    public Task InitializeAsync() => Task.CompletedTask;
    public Task DisposeAsync() { db.Dispose(); return Task.CompletedTask; }
    private void Error(int status, string code) =>
        api.Upload = (_, _) => throw new PlatformApiException((HttpStatusCode)status, code, 10);
    [Fact] public async Task TimeoutRetainsUploadForRetry()
    {
        api.Upload = (_,_)=>throw new TimeoutException();
        await worker.StepAsync();
        Assert.Equal("TIMEOUT",db.Find("h1")!.Error);
        Assert.Equal(now+60,db.Find("h1")!.NextAttemptAt);
    }

    [Fact] public async Task UploadsPendingAndMarksReady()
    {
        await worker.StepAsync();
        Assert.Equal(12, db.Find("h1")!.AssetId);
        Assert.Equal(1, db.Counts().Ready);
    }
    [Fact] public async Task AtMostTwoUploadsInFlight()
    {
        Add(2); Add(3);
        var wait = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
        api.Upload = (_, _) => wait.Task;
        var steps = Enumerable.Range(0, 3).Select(_ => worker.StepAsync()).ToArray();
        Assert.Equal(2, api.Uploads);
        wait.SetResult(7);
        await Task.WhenAll(steps);
        Assert.Equal(3, db.Counts().Ready);
    }
    [Fact] public async Task NewestFirst()
    {
        Add(2); await worker.StepAsync();
        Assert.Equal("ready", db.Find("h2")!.State);
    }
    [Fact] public async Task BusyRetriesAfterRetryAfterWithoutCountingFailure()
    {
        Error(429, "BUSY");
        await worker.StepAsync();
        Assert.InRange(db.Find("h1")!.NextAttemptAt, now + 10, now + 13);
        Assert.Equal(0, db.Find("h1")!.Attempts);
    }
    [Fact] public async Task QuotaPausesWholeQueueUntilRetryAfter()
    {
        Error(429, "QUOTA_EXCEEDED");
        await worker.StepAsync();
        Add(2); now += 9;
        Assert.False(await worker.StepAsync());
        now++;
        Assert.True(await worker.StepAsync());
    }
    [Fact] public async Task TransientFailureBacksOffOneFiveThenFails()
    {
        Error(503, "RETRY_LATER");
        await worker.StepAsync();
        Assert.Equal(now + 60, db.Find("h1")!.NextAttemptAt);
        now += 60;
        api.Upload = (_, _) => throw new HttpRequestException();
        await worker.StepAsync();
        Assert.Equal(now + 300, db.Find("h1")!.NextAttemptAt);
        now += 300;
        api.Upload = (_, _) => throw new TaskCanceledException();
        await worker.StepAsync();
        Assert.Equal(3, db.Find("h1")!.Attempts);
        Assert.Equal("failed", db.Find("h1")!.State);
    }
    [Theory, InlineData(400, "BAD_UPLOAD"), InlineData(422, "MODEL_REJECTED")]
    public async Task BadUploadAndModelRejectedFailImmediately(int status, string code)
    {
        Error(status, code);
        await worker.StepAsync();
        Assert.Equal(code, db.Find("h1")!.Error);
        Assert.Equal(1, db.Counts().Failed);
    }
    [Fact] public async Task SourceNotActiveStopsQueueAndKeepsPending()
    {
        Error(409, "SOURCE_NOT_ACTIVE");
        await worker.StepAsync();
        Assert.False(await worker.StepAsync());
        Assert.Equal("pending", db.Find("h1")!.State);
    }
    [Fact] public async Task DeviceRevokedRaisesEvent()
    {
        var revoked = false;
        worker.DeviceRevoked += () => revoked = true;
        Error(401, "DEVICE_REVOKED");
        await worker.StepAsync();
        Assert.True(revoked);
        Assert.False(await worker.StepAsync());
    }
    [Fact] public async Task OneFailureDoesNotBlockOthers()
    {
        for (int i = 2; i <= 6; i++) Add(i);
        api.Prepare = h => h == "h6" ? throw new PreparationException("DECODE_ERROR") : new([1], 1, 1, "");
        for (int i = 0; i < 6; i++) await worker.StepAsync();
        Assert.Equal(new IndexCounts(5, 0, 1), db.Counts());
    }
    [Fact] public async Task PausedQueueUploadsNothing()
    {
        worker.Pause();
        Add(2); Add(3);
        Assert.False(await worker.StepAsync());
        Assert.Equal(0, api.Uploads);
        Assert.Equal(3, db.Counts().Pending);
    }
    [Fact] public async Task OcrUnavailableKeepsPendingAndStops()
    {
        api.Prepare = _ => throw new PreparationException("OCR_UNAVAILABLE");
        await worker.StepAsync();
        Assert.True(worker.OcrUnavailable);
        Assert.False(await worker.StepAsync());
        Assert.Equal(1, db.Counts().Pending);
    }
}

public class StartupReconcileTests : TempFolder
{
    [Fact] public async Task KnownHashesBecomeReadyWithoutUpload()
    {
        using var db = new LocalIndex(Root);
        db.Record("a", 2, 1, "h", 1);
        db.Record("b", 2, 1, "g", 1);
        var api = new FakeDevice { Lookup = _ => new() { ["h"] = 1, ["g"] = 2 } };
        await StartupReconcile.RunAsync(db, api, "test", default);
        Assert.Equal(2, db.Counts().Ready);
        Assert.Equal(0, api.Uploads);
    }
    [Fact] public async Task BatchesOfFiveHundred()
    {
        using var db = new LocalIndex(Root);
        for (int i = 0; i < 1200; i++) db.Record(i.ToString(), 2, 1, i.ToString(), 1);
        var api = new FakeDevice();
        await StartupReconcile.RunAsync(db, api, "test", default);
        Assert.Equal([500, 500, 200], api.Batches);
    }
}

public class SourceRunnerTests : TempFolder
{
    [Theory]
    [InlineData("401")]
    [InlineData("mismatch")]
    [InlineData("missing")]
    [InlineData("pause")]
    [InlineData("offline")]
    [InlineData("replace")]
    public async Task PeriodicMeDetectsChanges(string change)
    {
        var paths = new LocalPaths(Core.Config.SiteKey.Dev, Root);
        string root = Path.Combine(Root,"images");
        if (change != "offline") Directory.CreateDirectory(root);
        var initial = new DeviceSource(3,root,change=="offline"?"UNAVAILABLE":"ACTIVE",0);
        int calls = 0;
        var api = new FakeDevice { Source = initial };
        api.Me = _=>
        {
            if (Interlocked.Increment(ref calls)==1) return Task.FromResult(new DeviceInfo(1,"test",7,initial));
            if (change is "401" or "offline") throw new PlatformApiException(HttpStatusCode.Unauthorized,"DEVICE_REVOKED");
            return Task.FromResult(new DeviceInfo(1,"test",change=="mismatch"?8:7,change switch
            {
                "missing" => null,
                "replace" => initial with { Id=5 },
                _ => initial with { Status="PAUSED" }
            }));
        };
        int revoked = 0;
        await using var runner = new SourceRunner(paths,new(1,"test",7),api,api,meInterval:TimeSpan.FromMilliseconds(100));
        runner.DeviceRevoked += ()=>Interlocked.Increment(ref revoked);
        await runner.StartAsync();
        if (change=="missing")
            await Until(()=>calls>=2 && runner.Status==null && !File.Exists(Path.Combine(paths.UserDir(7),"index.db")));
        else if (change=="pause") await Until(()=>runner.Status=="PAUSED");
        else if (change=="replace") await Until(()=>runner.SourceId==5);
        else await Until(()=>revoked==1);
    }

    private static async Task Until(Func<bool> check)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        while (!check()) await Task.Delay(30,timeout.Token);
    }

    [Theory]
    [InlineData("ACTIVE",false)]
    [InlineData("PAUSED",false)]
    [InlineData("ACTIVE",true)]
    public async Task RootRenamedGoesUnavailableAndRecoversWithFullScan(string status,bool remove)
    {
        var root = Directory.CreateDirectory(Path.Combine(Root,"images")).FullName;
        var gone = Path.Combine(Root,"gone");
        var paths = new LocalPaths(Core.Config.SiteKey.Dev,Root);
        var api = new FakeDevice { Source = new(3,root,status,0) };
        int deletes = 0;
        long now = 100;
        api.Delete = (_,_) => { Interlocked.Increment(ref deletes); return Task.CompletedTask; };
        using (var db = new LocalIndex(paths.UserDir(7)))
        {
            db.SetSource(3,root,status);
            for (int i=1; i<=3; i++) FileAt($"images/{i}.png",i.ToString());
            await new FolderScanner(root,db,delay: (_,_)=>Task.CompletedTask).ScanAndConfirmAsync();
            foreach (var hash in db.PendingHashes()) db.Ready(hash,12);
        }
        await using var runner = new SourceRunner(paths,new(1,"test",7),api,api,
            rootCheck:TimeSpan.FromMilliseconds(50), clock:()=>Interlocked.Read(ref now));
        await runner.StartAsync();
        Directory.Move(root,gone);
        await Until(()=>api.Source?.Status=="UNAVAILABLE");
        Assert.Equal("UNAVAILABLE",runner.Status);
        using var read = new LocalIndex(paths.UserDir(7));
        var round = read.ScanRound;
        Assert.Equal(3,read.Counts().Ready);
        Assert.Null(read.NextConfirmation);
        if (remove) File.Delete(Path.Combine(gone,"1.png"));
        Directory.Move(gone,root);
        await Until(()=>runner.Status==status && read.ScanRound>round && !runner.Scanning);
        Assert.Equal(new[]{"UNAVAILABLE",status},api.Calls);
        Assert.Null(read.Meta("statusBeforeUnavailable"));
        Assert.Equal(0,deletes);
        if (!remove) { Assert.Null(read.NextConfirmation); return; }
        Assert.Equal(131,read.NextConfirmation);
        Interlocked.Add(ref now,31);
        runner.RequestScan();
        await Until(()=>Volatile.Read(ref deletes)==1 && runner.Counts.Ready==2);
    }

    [Fact] public async Task StartupWithUnavailableSourceStillSendsConfirmedDeletionAndRecovers()
    {
        var paths = new LocalPaths(Core.Config.SiteKey.Dev,Root);
        var root = Path.Combine(Root,"missing");
        using (var db = new LocalIndex(paths.UserDir(7)))
        {
            db.SetSource(3,root,"UNAVAILABLE");
            db.SetMeta("statusBeforeUnavailable","PAUSED");
            DeletionWorkerTests.Seed(db);
        }
        var signal = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
        var api = new FakeDevice
        {
            Source = new(3,root,"UNAVAILABLE",0),
            Delete = (id,_)=>{ signal.TrySetResult(id); return Task.CompletedTask; }
        };
        await using var runner = new SourceRunner(paths,new(1,"test",7),api,api,rootCheck:TimeSpan.FromMilliseconds(50));
        await runner.StartAsync();
        Assert.Equal(42,await signal.Task.WaitAsync(TimeSpan.FromSeconds(5)));
        Assert.Empty(api.Calls);
        Directory.CreateDirectory(root);
        await Until(()=>runner.Status=="PAUSED");
        Assert.Equal(["PAUSED"],api.Calls);
    }

    [Fact] public async Task PauseReplyWhileDisconnectedRetainsIntentForRecovery()
    {
        var paths = new LocalPaths(Core.Config.SiteKey.Dev,Root);
        var root = Directory.CreateDirectory(Path.Combine(Root,"images")).FullName;
        var api = new FakeDevice { Source = new(3,root,"ACTIVE",0) };
        await using var runner = new SourceRunner(paths,new(1,"test",7),api,api,rootCheck:TimeSpan.FromMilliseconds(50));
        await runner.StartAsync();
        var away = Path.Combine(Root,"gone");
        Directory.Move(root,away);
        await Until(()=>api.Source?.Status=="UNAVAILABLE");
        runner.Pause();
        Assert.Equal("UNAVAILABLE",runner.Status);
        Directory.Move(away,root);
        await Until(()=>runner.Status=="PAUSED");
        Assert.Equal("PAUSED",api.Source!.Status);
    }

    [Fact] public async Task PausedSourceStillSyncsDeletion()
    {
        var paths = new LocalPaths(Core.Config.SiteKey.Dev,Root);
        var root = Directory.CreateDirectory(Path.Combine(Root,"pictures")).FullName;
        using (var db = new LocalIndex(paths.UserDir(7)))
        {
            db.SetSource(3,root,"PAUSED");
            DeletionWorkerTests.Seed(db);
        }
        FileAt("pictures/added.png");
        var deleted = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
        var uploaded = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int deletes = 0;
        var api = new FakeDevice
        {
            Source = new(3,root,"PAUSED",0),
            Delete = (id,_) => { Interlocked.Increment(ref deletes); deleted.TrySetResult(id); return Task.CompletedTask; },
            Upload = (_,_) => { uploaded.TrySetResult(); return Task.FromResult(1L); }
        };
        await using var runner = new SourceRunner(paths,new(1,"test",7),api,api);
        await runner.StartAsync();
        Assert.Equal(42,await deleted.Task.WaitAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(1,runner.Counts.Pending);
        Assert.Equal(0,api.Uploads);
        runner.Resume();
        await uploaded.Task.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(1,api.Uploads);
        Assert.Equal(1,deletes);
    }

    [Trait("Category", "FileSystem")]
    [Fact] public async Task PausingDuringUploadStillIndexesNewFiles()
    {
        var root = Directory.CreateDirectory(Path.Combine(Root, "pictures")).FullName;
        FileAt("pictures/start.png");
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource<long>(TaskCreationOptions.RunContinuationsAsynchronously);
        var api = new FakeDevice
        {
            Source = new(3, root, "ACTIVE", 0),
            Upload = (_, ct) => { started.TrySetResult(); return release.Task.WaitAsync(ct); }
        };
        var paths = new LocalPaths(Core.Config.SiteKey.Dev, Root);
        await using var runner = new SourceRunner(paths, new(1,"test",7), api, api);
        await runner.StartAsync();
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        runner.Pause();
        FileAt("pictures/added.png", "different");
        for (int i = 0; i < 60 && runner.Counts.Pending < 2; i++) await Task.Delay(100);
        Assert.Equal(2, runner.Counts.Pending);
        Assert.Equal(1, api.Uploads);
        release.SetResult(9);
    }

    [Fact] public async Task SwitchingAccountStopsPreviousRunner()
    {
        var paths = new LocalPaths(Core.Config.SiteKey.Dev, Root);
        var accounts = new AccountCoordinator(paths);
        var api = new FakeDevice { Source = new(3, Directory.CreateDirectory(Path.Combine(Root,"pictures")).FullName, "ACTIVE", 0) };
        using var session = new SourceSession(paths, accounts, api, api);
        await accounts.RefreshAsync(() => Task.FromResult(new AccountState(7)));
        accounts.Bind(new(1, "test", 7));
        await session.Settled;
        var old = Assert.IsType<SourceRunner>(session.Current);
        var probe = new TaskCompletionSource<AccountState>();
        var refresh = accounts.RefreshAsync(() => probe.Task, "login");
        Assert.True(old.Stopped);
        probe.SetResult(new(8));
        await refresh;
        await session.Settled;
        Assert.Null(session.Current);
    }

    [Fact] public async Task AdoptsServerSourceAfterReinstall()
    {
        var paths = new LocalPaths(Core.Config.SiteKey.Dev, Root);
        var api = new FakeDevice { Source = new(3, Directory.CreateDirectory(Path.Combine(Root,"pictures")).FullName, "PAUSED", 0) };
        FileAt("pictures/added.png");
        await using var runner = new SourceRunner(paths, new(1,"test",7), api, api);
        await runner.StartAsync();
        Assert.Equal("PAUSED", runner.Status);
        Assert.Equal(1, runner.Counts.Pending);
        Assert.Equal(0, api.Uploads);
        Assert.True(File.Exists(Path.Combine(paths.UserDir(7),"index.db")));
    }
}
