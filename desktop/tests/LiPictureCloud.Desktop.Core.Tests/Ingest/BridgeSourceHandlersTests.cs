using LiPictureCloud.Desktop.Core.Bridge;
using System.Net;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public class FolderRulesTests : TempFolder
{
    [Theory, InlineData(@"C:\"), InlineData(@"D:\")]
    public void DriveRootRejected(string path) => Assert.False(FolderRules.Allowed(path, Root));

    [Fact] public void AppDataRejected()
    {
        var data = Path.Combine(Root, "LiPictureCloud");
        var child = Directory.CreateDirectory(Path.Combine(data,"dev"));
        Assert.False(FolderRules.Allowed(Root, data));
        Assert.False(FolderRules.Allowed(data, data));
        Assert.False(FolderRules.Allowed(child.FullName, data));
        Assert.True(FolderRules.Allowed(Directory.CreateDirectory(data + "Images").FullName, data));
    }

    [Fact] public void EstimatesMatchProductCopy()
    {
        var result = FolderRules.Estimate(Root, Enumerable.Repeat("q.png", 1000));
        Assert.Equal(7000, result.EstSeconds);
        Assert.Equal(1.20m, result.EstCost);
        Assert.False(result.Capped);
    }

    [Fact] public void CountingStopsAtCap()
    {
        var result = FolderRules.Estimate(Root, Enumerable.Repeat("q.png", 200001));
        Assert.True(result.Capped);
        Assert.Equal(200000, result.ImageCount);
    }
}

public class BridgeSourceHandlersTests : TempFolder
{
    private readonly FakeDevice api = new();
    private readonly AccountCoordinator accounts;
    private readonly SourceHandlers handlers;
    private readonly string chosen;
    private bool? autostart;
    private int starts;

    public BridgeSourceHandlersTests()
    {
        var paths = new LocalPaths(Core.Config.SiteKey.Dev,Root);
        accounts = new(paths);
        chosen = Directory.CreateDirectory(Path.Combine(Root,"images")).FullName;
        handlers = new(paths, accounts, api, () => chosen, enabled => autostart = enabled, () => starts++);
    }

    private async Task LoginAsync(bool pair = true)
    {
        await accounts.RefreshAsync(() => Task.FromResult(new AccountState(7)));
        if (pair) accounts.Bind(new(1, "fixture", 7));
    }

    [Fact] public async Task EnableRequiresPairing()
    {
        await LoginAsync(false);
        var error = await Assert.ThrowsAsync<BridgeError>(() => handlers.EnableAsync(chosen, false));
        Assert.Equal("NOT_PAIRED", error.Code);
        Assert.Empty(api.Calls);
    }

    [Fact] public async Task EnableMapsConflict()
    {
        await LoginAsync();
        await handlers.PickAsync();
        api.Conflict = true;
        var error = await Assert.ThrowsAsync<BridgeError>(() => handlers.EnableAsync(chosen, true));
        Assert.Equal("SOURCE_EXISTS", error.Code);
        Assert.Null(autostart);
        Assert.Equal(0, starts);
    }

    [Theory, InlineData(true), InlineData(false)]
    public async Task EnableWritesAutostartChoice(bool enable)
    {
        await LoginAsync();
        await handlers.PickAsync();
        Assert.Equal(3, await handlers.EnableAsync(chosen, enable));
        Assert.Equal(enable, autostart);
        Assert.Equal(1, starts);
    }

    [Fact] public async Task DefersModalPickerUntilWebMessageCallbackReturns()
    {
        await LoginAsync();
        int caller = Environment.CurrentManagedThreadId;
        bool returning = false, reentered = false;
        var handlers = new SourceHandlers(new LocalPaths(Core.Config.SiteKey.Dev, Root), accounts, api,
            () =>
            {
                reentered = Environment.CurrentManagedThreadId == caller && !returning;
                return null;
            }, _ => { }, () => { });
        var choice = handlers.PickAsync();
        returning = true;
        Assert.Null(await choice);
        Assert.False(reentered);
    }

    [Fact] public async Task PickFolderDoesNoNetwork()
    {
        await LoginAsync();
        FileAt("images/a.png");
        FileAt("images/b.txt");
        var result = await handlers.PickAsync();
        Assert.Equal(1, result!.ImageCount);
        Assert.Empty(api.Calls);
        Assert.Null(autostart);
        Assert.Equal(0, starts);
    }

    [Fact] public async Task PauseCallsPatchThenStopsQueue()
    {
        await LoginAsync();
        var source = new ControlStub(api);
        var controls = new SourceControls(accounts, api, () => source);
        await controls.SetPausedAsync(true);
        Assert.Equal(["PAUSED", "pause"], api.Calls);
        Assert.Equal("PAUSED", controls.Status().SourceStatus);
        await controls.SetPausedAsync(false);
        Assert.Equal(["PAUSED", "pause", "ACTIVE", "resume"], api.Calls);
        Assert.Equal("ACTIVE", controls.Status().SourceStatus);
    }

    [Trait("Category", "FileSystem")]
    [Fact] public async Task PauseIndexesNewImageAndResumeUploadsIt()
    {
        await LoginAsync();
        api.Source = new(3, chosen, "ACTIVE", 0);
        var paths = new LocalPaths(Core.Config.SiteKey.Dev, Root);
        await using var runner = new SourceRunner(paths, accounts.Credential!, api, new ImagePreparer());
        await runner.StartAsync();
        var controls = new SourceControls(accounts, api, () => runner);
        await controls.SetPausedAsync(true);
        using (var image = new System.Drawing.Bitmap(140, 90))
            image.Save(Path.Combine(chosen,"example.png"), System.Drawing.Imaging.ImageFormat.Png);
        for (int i = 0; i < 100 && controls.Status().Pending == 0; i++) await Task.Delay(100);
        Assert.Equal(1, controls.Status().Pending);
        Assert.Equal(0, api.Uploads);
        await controls.SetPausedAsync(false);
        for (int i = 0; i < 100 && controls.Status().Ready == 0; i++) await Task.Delay(100);
        Assert.Equal(1, controls.Status().Ready);
        Assert.Equal(1, api.Uploads);
        Assert.Equal(0, controls.Status().Pending);
    }

    [Fact] public async Task RevocationClearsVisibleCountsAndSignalsBridge()
    {
        await LoginAsync();
        api.Source = new(3, chosen, "ACTIVE", 0);
        FileAt("images/item.png");
        var paths = new LocalPaths(Core.Config.SiteKey.Dev, Root);
        var revoked = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        api.Upload = (_, _) => throw new PlatformApiException(HttpStatusCode.Unauthorized, "DEVICE_REVOKED");
        await using var runner = new SourceRunner(paths, accounts.Credential!, api, api);
        var controls = new SourceControls(accounts, api, () => runner);
        runner.Changed += () => { if (runner.Stopped) revoked.TrySetResult(); };
        await runner.StartAsync();
        await revoked.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Null(controls.Status().Root);
    }

    [Fact] public async Task ExpiredSessionDoesNotExposeSourceOrCounts()
    {
        await LoginAsync();
        var source = new ControlStub(api);
        var controls = new SourceControls(accounts, api, () => source);
        Assert.Equal("folder", controls.Status().Root);
        await accounts.RefreshAsync(() => Task.FromResult(new AccountState(null)));
        Assert.Null(controls.Status().Root);
        Assert.Equal(0, controls.Status().Ready);
        Assert.Throws<BridgeError>(() => controls.RetryFailed());
    }

    [Fact] public void RetryFailedSkipsPermanentErrors()
    {
        using var db = new LocalIndex(Root);
        foreach (var code in new[] { "BAD_UPLOAD", "MODEL_REJECTED", "TOO_LARGE", "DECODE_ERROR", "TIMEOUT" })
        {
            db.Record(code, 5, 1, code, 1);
            db.Fail(code, code, 3);
        }
        Assert.Equal(1, db.RetryFailed());
        Assert.Equal(0, db.Find("TIMEOUT")!.Attempts);
        Assert.Equal(new IndexCounts(0,1,4), db.Counts());
    }

    private sealed class ControlStub(FakeDevice api) : ISourceControl
    {
        public string? Status { get; private set; } = "ACTIVE";
        public string Root => "folder";
        public bool Stopped => false;
        public IndexCounts Counts => new(1, 2, 3);
        public bool Scanning => false;
        public long QuotaUntil => 0;
        public bool OcrUnavailable => false;
        public FailureList ListFailures() => new(0, 0, []);
        public int RetryFailed() => 1;
        public void Pause() { api.Calls.Add("pause"); Status = "PAUSED"; }
        public void Resume() { api.Calls.Add("resume"); Status = "ACTIVE"; }
    }

    [Fact] public async Task PageCannotSubstitutePathOrReuseAnotherAccountsSelection()
    {
        await LoginAsync();
        await handlers.PickAsync();
        await Assert.ThrowsAsync<BridgeError>(() => handlers.EnableAsync(Root, false));
        await accounts.RefreshAsync(() => Task.FromResult(new AccountState(8)), "login");
        accounts.Bind(new(2,"fixture",8));
        await Assert.ThrowsAsync<BridgeError>(() => handlers.EnableAsync(chosen, false));
        Assert.Empty(api.Calls);
    }
}
