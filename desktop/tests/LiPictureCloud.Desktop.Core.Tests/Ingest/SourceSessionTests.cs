using System.Net;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public class SourceSessionTests : TempFolder, IAsyncLifetime
{
    private readonly LocalPaths paths;
    private readonly AccountCoordinator accounts;
    private readonly FakeDevice api = new();
    private readonly SourceSession session;
    private readonly SourceControls controls;
    private readonly string original;
    private string Index => Path.Combine(paths.UserDir(7),"index.db");
    private readonly DeviceCredential device = new(1,"fixture",7);

    public SourceSessionTests()
    {
        paths = new(Core.Config.SiteKey.Dev, Root);
        accounts = new(paths);
        original = FileAt("images/original.txt");
        api.Source = new(3,Path.GetDirectoryName(original)!,"ACTIVE",0);
        session = new(paths,accounts,api,api);
        controls = new(accounts,api,()=>session.Current,session);
    }

    public async Task InitializeAsync()
    {
        await accounts.RefreshAsync(()=>Task.FromResult(new AccountState(7)));
        accounts.Bind(device);
        await session.Settled;
        Assert.True(File.Exists(Index));
        Directory.CreateDirectory(Path.GetDirectoryName(paths.ThumbFile(7,1))!);
        File.WriteAllText(paths.ThumbFile(7,1),"cached");
    }

    public async Task DisposeAsync() { session.Dispose(); await session.Settled; }

    [Theory, InlineData("switch"), InlineData("expired"), InlineData("remove"), InlineData("stop")]
    public async Task FailuresRequireTheCurrentVerifiedSource(string transition)
    {
        Assert.Empty(controls.ListFailures().Items);
        switch (transition)
        {
            case "switch": await accounts.RefreshAsync(() => Task.FromResult(new AccountState(8)), "login"); break;
            case "expired": await accounts.RefreshAsync(() => Task.FromResult(new AccountState(null))); break;
            case "remove": await controls.RemoveSourceAsync(); break;
            case "stop": session.Current!.Stop(); break;
        }
        await session.Settled;
        Assert.Equal("SOURCE_NOT_ACTIVE", Assert.Throws<BridgeError>(() => controls.ListFailures()).Code);
    }

    [Fact] public async Task FailureListIsHiddenBeforeTheAccountProbeReturns()
    {
        var probe = new TaskCompletionSource<AccountState>(TaskCreationOptions.RunContinuationsAsynchronously);
        var refresh = accounts.RefreshAsync(() => probe.Task, "login");
        Assert.Equal("SOURCE_NOT_ACTIVE", Assert.Throws<BridgeError>(() => controls.ListFailures()).Code);
        probe.SetResult(new AccountState(7));
        await refresh;
        await session.Settled;
        Assert.Empty(controls.ListFailures().Items);
    }

    [Theory, InlineData("revoked"), InlineData("identity")]
    public async Task ImmediateDenialRemovesOnlyThisDevicesState(string reason)
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var cleared = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        session.DeviceRevoked += () => cleared.TrySetResult();
        var old = session.Current!;
        api.Me = _ =>
        {
            entered.TrySetResult();
            if (reason == "revoked") throw new PlatformApiException(HttpStatusCode.Unauthorized, "DEVICE_REVOKED");
            return Task.FromResult(new DeviceInfo(2, "test", 7, api.Source));
        };
        controls.RequestVerify();
        Assert.Null(old.Preview);
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(1));
        await cleared.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Null(session.Current);
        Assert.Null(accounts.Credential);
        Assert.Null(new DeviceCredentialStore(paths).Load(7));
        Assert.False(File.Exists(Index));
        Assert.False(File.Exists(paths.ThumbFile(7,1)));
        Assert.True(File.Exists(original));
    }

    [Fact] public async Task ConfirmedSourceRemovalLeavesDeviceBoundAndAvailableForAnotherCheck()
    {
        var removed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var again = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int revoked = 0;
        session.DeviceRevoked += () => revoked++;
        session.Changed += () =>
        {
            if (session.Current is { Status: null } && !File.Exists(Index)) removed.TrySetResult();
        };
        api.Source = null;
        controls.RequestVerify();
        await removed.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(device, accounts.Credential);
        Assert.Null(session.Current!.Preview);
        Assert.True(File.Exists(original));
        Assert.Equal(0, revoked);
        api.Me = _ => { again.TrySetResult(); return Task.FromResult(new DeviceInfo(1, "test", 7)); };
        controls.RequestVerify();
        await again.Task.WaitAsync(TimeSpan.FromSeconds(1));
    }

    [Theory, InlineData("proxy401"), InlineData("timeout"), InlineData("incomplete")]
    public async Task FailedCheckKeepsDataButOnlyAFreshSuccessReopensPreview(string failure)
    {
        int attempts = 0, revoked = 0;
        var old = session.Current!.Preview;
        var failed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var restored = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        session.Changed += () => { if (session.Current?.Preview != null) restored.TrySetResult(); };
        session.DeviceRevoked += () => revoked++;
        api.Me = _ =>
        {
            if (Interlocked.Increment(ref attempts) == 1)
            {
                failed.SetResult();
                throw failure switch
                {
                    "proxy401" => new PlatformApiException(HttpStatusCode.Unauthorized,"INVALID_RESPONSE"),
                    "timeout" => new TimeoutException(),
                    _ => new InvalidDataException()
                };
            }
            return Task.FromResult(new DeviceInfo(1, "test", 7, api.Source));
        };
        controls.RequestVerify();
        await failed.Task.WaitAsync(TimeSpan.FromSeconds(1));
        Assert.Null(session.Current!.Preview);
        Assert.Equal(device, new DeviceCredentialStore(paths).Load(7));
        Assert.True(File.Exists(Index));
        Assert.True(File.Exists(paths.ThumbFile(7, 1)));
        Assert.True(File.Exists(original));
        Assert.Equal(0, revoked);
        controls.RequestVerify();
        await restored.Task.WaitAsync(TimeSpan.FromSeconds(1));
        Assert.NotNull(session.Current.Preview);
        Assert.NotSame(old, session.Current.Preview);
        Assert.Equal(2, attempts);
    }

    [Theory, InlineData(false, 8), InlineData(true, 8), InlineData(false, 7), InlineData(true, 7)]
    public async Task LateVerificationCannotRestoreOrRevokeAfterSwitchOrRebind(bool denied, long user)
    {
        var old = session.Current!;
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var late = new TaskCompletionSource<DeviceInfo>(TaskCreationOptions.RunContinuationsAsynchronously);
        int revoked = 0;
        session.DeviceRevoked += () => revoked++;
        api.Me = _ => { entered.TrySetResult(); return late.Task; };
        try
        {
            controls.RequestVerify();
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(1));
            if (user != 7) await accounts.RefreshAsync(() => Task.FromResult(new AccountState(user)), "login");
            var next = new DeviceCredential(2, "replacement", user);
            int nextCalls = 0;
            api.Me = _ =>
            {
                Interlocked.Increment(ref nextCalls);
                return Task.FromResult(new DeviceInfo(2, "test", user));
            };
            accounts.Bind(next);
            await session.Settled.WaitAsync(TimeSpan.FromSeconds(5));
            if (denied) late.SetException(new PlatformApiException(HttpStatusCode.Unauthorized, "DEVICE_REVOKED"));
            else late.SetResult(new(1, "test", 7, api.Source));
            Assert.Equal(1, Volatile.Read(ref nextCalls)); // only the new runner's startup
            Assert.Null(old.Preview);
            Assert.True(old.Stopped);
            Assert.Equal(next, accounts.Credential);
            Assert.Null(session.Current!.Preview);
            Assert.Equal(0, revoked);
        }
        finally { late.TrySetCanceled(); }
    }

    [Theory, InlineData(false), InlineData(true)]
    public async Task ExpiryWhileCheckingCannotReopenPreviewEvenIfTheSameUserReturns(bool returnBeforeReply)
    {
        var source = api.Source!;
        api.Source = null;
        session.Restart();
        await session.Settled;
        var runner = session.Current!;
        Assert.Null(runner.SourceId);
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var reply = new TaskCompletionSource<DeviceInfo>(TaskCreationOptions.RunContinuationsAsynchronously);
        var scanned = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var reopened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        api.Me = token => { entered.TrySetResult(); return reply.Task.WaitAsync(token); };
        runner.Changed += () =>
        {
            if (runner.Scanning) scanned.TrySetResult();
            if (runner.Preview != null) reopened.TrySetResult();
        };
        controls.RequestVerify();
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(1));
        await accounts.RefreshAsync(() => Task.FromResult(new AccountState(null)));
        if (returnBeforeReply) await accounts.RefreshAsync(() => Task.FromResult(new AccountState(7)));
        reply.SetResult(new(1, "test", 7, source));
        await scanned.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Same(runner, session.Current);
        Assert.False(reopened.Task.IsCompleted);
        Assert.Null(runner.Preview);
        if (!returnBeforeReply) await accounts.RefreshAsync(() => Task.FromResult(new AccountState(7)));
        controls.RequestVerify();
        await reopened.Task.WaitAsync(TimeSpan.FromSeconds(1));
        Assert.NotNull(runner.Preview);
    }

    [Fact] public async Task ExpiredPageCannotTriggerADeviceRequestForTheBackgroundAccount()
    {
        await accounts.RefreshAsync(() => Task.FromResult(new AccountState(null)));
        Assert.NotNull(accounts.Credential);
        Assert.Null(accounts.VerifiedUserId);
        int calls = 0;
        api.Me = _ => { Interlocked.Increment(ref calls); return Task.FromResult(new DeviceInfo(1,"test",7)); };
        Assert.False(session.RequestVerify());
        controls.RequestVerify();
        await accounts.RefreshAsync(() => Task.FromResult(new AccountState(null)), "logout");
        await session.Settled;
        Assert.False(session.RequestVerify());
        Assert.Equal(0, calls);
    }

    [Fact] public async Task RemoveSourceClearsLocalButKeepsCredential()
    {
        await controls.RemoveSourceAsync();
        await session.Settled;
        Assert.Null(controls.Status().SourceStatus);
        Assert.Equal(device,new DeviceCredentialStore(paths).Load(7));
        Assert.False(File.Exists(Index));
        Assert.False(Directory.Exists(Path.GetDirectoryName(paths.ThumbFile(7,1))));
        Assert.True(File.Exists(original));
        var error = await Assert.ThrowsAsync<BridgeError>(()=>controls.RemoveSourceAsync());
        Assert.Equal("SOURCE_NOT_ACTIVE",error.Code);
        Assert.Single(api.Calls);
    }

    [Fact] public async Task RemoveSourceFailureKeepsEverything()
    {
        api.Remove = _=>throw new PlatformApiException(HttpStatusCode.ServiceUnavailable,"RETRY_LATER");
        var error = await Assert.ThrowsAsync<BridgeError>(()=>controls.RemoveSourceAsync());
        Assert.Equal("RETRY_LATER",error.Code);
        Assert.True(File.Exists(Index));
        Assert.True(File.Exists(paths.ThumbFile(7,1)));
        Assert.Equal(device,accounts.Credential);
        Assert.Equal("ACTIVE",controls.Status().SourceStatus);
    }

    [Fact] public async Task ForeignOriginRejectedAndAccountChangeRejectsLateRemoval()
    {
        var bridge = new BridgeDispatcher(new("http://localhost:5174"));
        bridge.Register("removeSource",async _=>{ await controls.RemoveSourceAsync(); return null; });
        const string json = """{"id":"1","type":"removeSource","payload":{}}""";
        Assert.Null(await bridge.HandleAsync("http://localhost:5173",json));
        Assert.Empty(api.Calls);
        var wait = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        api.Remove = _=>wait.Task;
        var late = bridge.HandleAsync("http://localhost:5174",json);
        Assert.Single(api.Calls);
        await accounts.RefreshAsync(()=>Task.FromResult(new AccountState(7)),"login");
        var replacement = new DeviceCredential(2,"replacement",7);
        api.Me = _=>Task.FromResult(new DeviceInfo(2,"test",7,api.Source));
        accounts.Bind(replacement);
        await session.Settled;
        wait.SetResult();
        Assert.Contains("ACCOUNT_CHANGED",await late);
        Assert.True(File.Exists(Index));
        Assert.Equal(replacement,new DeviceCredentialStore(paths).Load(7));
    }

    [Fact] public async Task OldRevocationCannotForgetReplacementOnSameAccount()
    {
        var replacement = new DeviceCredential(2,"replacement",7);
        api.Me = _=>Task.FromResult(new DeviceInfo(2,"test",7,api.Source));
        accounts.Bind(replacement);
        await session.Settled;
        Assert.False(accounts.Forget(7,device));
        Assert.Equal(replacement,accounts.Credential);
        Assert.Equal(replacement,new DeviceCredentialStore(paths).Load(7));
        Assert.True(File.Exists(Index));
    }

    [Fact] public async Task RevocationInvalidatesTokenEvenWhenThumbLocked()
    {
        using var locked = File.Open(paths.ThumbFile(7,1),FileMode.Open,FileAccess.Read,FileShare.None);
        var signal = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        session.DeviceRevoked += ()=>signal.TrySetResult();
        api.Me = _=>throw new PlatformApiException(HttpStatusCode.Unauthorized,"DEVICE_REVOKED");
        session.Restart();
        await signal.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Null(accounts.Credential);
        Assert.Null(new DeviceCredentialStore(paths).Load(7));
    }

    [Fact] public async Task DeviceRevokedForgetsCredentialAndNotifiesOnceWithoutTouchingOtherAccount()
    {
        var other = new DeviceCredential(2,"other",8);
        var store = new DeviceCredentialStore(paths);
        store.Save(8,other);
        var otherDb = Path.Combine(paths.UserDir(8),"index.db");
        File.WriteAllText(otherDb,"preserve");
        int events = 0;
        var signal = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        session.DeviceRevoked += ()=>{ Interlocked.Increment(ref events); signal.TrySetResult(); };
        api.Me = _=>throw new PlatformApiException(HttpStatusCode.Unauthorized,"DEVICE_REVOKED");
        session.Restart();
        await signal.Task.WaitAsync(TimeSpan.FromSeconds(10));
        await session.Settled;
        Assert.Null(accounts.Credential);
        Assert.Null(store.Load(7));
        Assert.False(File.Exists(Index));
        Assert.False(File.Exists(paths.ThumbFile(7,1)));
        Assert.Equal(other,store.Load(8));
        Assert.Equal("preserve",File.ReadAllText(otherDb));
        Assert.True(File.Exists(original));
        Assert.Equal(1,events);
    }
}
