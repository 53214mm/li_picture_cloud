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
