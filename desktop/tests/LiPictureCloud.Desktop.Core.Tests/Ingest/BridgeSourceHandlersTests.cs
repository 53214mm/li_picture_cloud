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
