using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Tests.Accounts;

public class PairingFlowTests : IPairingClient, IDisposable
{
    private readonly DirectoryInfo temp = Directory.CreateTempSubdirectory();
    private readonly LocalPaths paths;
    private readonly AccountCoordinator accounts;
    private readonly PairingFlow flow;
    private int creates;
    private int polls;
    private TimeSpan elapsed;
    private Func<Task<PollResult>> poll = () => Task.FromResult(new PollResult(new(5,"fixture",7)));

    public PairingFlowTests()
    {
        paths = new LocalPaths(SiteKey.Test, temp.FullName);
        accounts = new(paths);
        flow = new(accounts, this, () => elapsed, (time, _) => { elapsed += time; return Task.CompletedTask; });
    }

    public Task<PairingTicket> CreateAsync(string name, CancellationToken token)
    {
        creates++;
        return Task.FromResult(new PairingTicket("id", "code", "fixture", 600));
    }

    public Task<PollResult> PollAsync(string id, string secret, CancellationToken token)
    {
        polls++;
        return poll();
    }

    private Task Login(long user) => accounts.RefreshAsync(() => Task.FromResult(new AccountState(user)), "login");

    [Fact]
    public async Task RequiresActiveUser()
    {
        var error = await Assert.ThrowsAsync<BridgeError>(() => flow.StartAsync());
        Assert.Equal("NOT_LOGGED_IN", error.Code);
        Assert.Equal(0, creates);
    }

    [Fact]
    public async Task SavesCredentialWhenApproverIsActiveUser()
    {
        await Login(7);
        var start = await flow.StartAsync();
        Assert.Equal("code", start.UserCode);
        Assert.Equal(5, await start.Completion);
        Assert.Equal(5, new DeviceCredentialStore(paths).Load(7)?.DeviceId);
        Assert.Equal(TimeSpan.FromSeconds(2), elapsed);
    }

    [Fact]
    public async Task RejectsTokenBoundToAnotherUser()
    {
        await Login(7);
        poll = () => Task.FromResult(new PollResult(new(6, "fixture", 8)));
        var start = await flow.StartAsync();
        Assert.Equal("PAIRED_BY_OTHER_USER", (await Assert.ThrowsAsync<BridgeError>(() => start.Completion)).Code);
        Assert.Null(new DeviceCredentialStore(paths).Load(7));
        Assert.Null(new DeviceCredentialStore(paths).Load(8));
    }

    [Fact]
    public async Task ExpiresAfterTenMinutes()
    {
        await Login(7);
        poll = () => Task.FromResult(new PollResult(null));
        var start = await flow.StartAsync();
        Assert.Equal("PAIRING_EXPIRED", (await Assert.ThrowsAsync<BridgeError>(() => start.Completion)).Code);
        Assert.Equal(TimeSpan.FromMinutes(10), elapsed);
        Assert.InRange(polls, 299, 300);
    }

    [Fact]
    public async Task AlreadyPairedReturnsExisting()
    {
        await Login(7);
        accounts.Bind(new(5, "fixture", 7));
        var start = await flow.StartAsync();
        Assert.Equal(5, start.DeviceId);
        Assert.Null(start.UserCode);
        Assert.Equal(0, creates);
    }

    [Fact]
    public async Task OldPollCannotSaveAfterSwitchAndReturn()
    {
        await Login(7);
        var pending = new TaskCompletionSource<PollResult>();
        poll = () => pending.Task;
        var start = await flow.StartAsync();
        await Login(8);
        await Login(7);
        pending.SetResult(new(new(5, "fixture", 7)));
        await Assert.ThrowsAsync<BridgeError>(() => start.Completion);
        Assert.Null(new DeviceCredentialStore(paths).Load(7));
    }

    public void Dispose() => temp.Delete(true);
}
