using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Tests.Accounts;

public class AccountCoordinatorTests : IDisposable
{
    private readonly DirectoryInfo temp = Directory.CreateTempSubdirectory();
    private readonly LocalPaths paths;
    private readonly AccountCoordinator accounts;

    public AccountCoordinatorTests()
    {
        paths = new LocalPaths(SiteKey.Test, temp.FullName);
        accounts = new(paths);
    }

    private Task Observe(long? user, string? change = null)
        => accounts.RefreshAsync(() => Task.FromResult(new AccountState(user)), change);

    [Theory]
    [InlineData("login")]
    [InlineData("register")]
    [InlineData("logout")]
    public async Task ExplicitChangeHidesVerifiedIdentityUntilSuccessfulProbe(string reason)
    {
        Assert.Null(accounts.VerifiedUserId);
        await Observe(7);
        Assert.Equal(7, accounts.VerifiedUserId);
        var probe = new TaskCompletionSource<AccountState>();
        var checking = accounts.RefreshAsync(() => probe.Task, reason);
        Assert.Null(accounts.VerifiedUserId);
        probe.SetResult(AccountState.Failed);
        await checking;
        Assert.Null(accounts.VerifiedUserId);
        await Observe(reason == "logout" ? null : 8);
        Assert.Equal(reason == "logout" ? (long?)null : 8, accounts.VerifiedUserId);
    }

    [Fact]
    public async Task ExpiredAccountCanContinueBackgroundOnlyUntilSameUserLogsInAgain()
    {
        await Observe(7);
        accounts.Bind(new(3, "fixture", 7));
        await accounts.RefreshAsync(() => Task.FromResult(AccountState.Failed));
        Assert.Equal(7, accounts.VerifiedUserId);
        await Observe(null);
        Assert.Equal(7, accounts.BackgroundUserId);
        Assert.NotNull(accounts.Credential);
        Assert.Null(accounts.VerifiedUserId);
        await Observe(7, "login");
        Assert.Equal(7, accounts.VerifiedUserId);
        await Observe(null, "logout");
        Assert.Null(accounts.VerifiedUserId);
        Assert.Null(accounts.Credential);
    }

    [Fact]
    public async Task LateSuccessDoesNotExposeAnOldIdentity()
    {
        var pending = new TaskCompletionSource<AccountState>();
        var first = accounts.RefreshAsync(() => pending.Task, "login");
        await Observe(8, "login");
        pending.SetResult(new(7));
        await first;
        Assert.Equal(8, accounts.VerifiedUserId);
    }

    [Fact]
    public async Task FirstObservationActivatesUser()
    {
        await Observe(7);
        Assert.Equal(7, accounts.ActiveUserId);
        Assert.Equal(7, accounts.BackgroundUserId);
        Assert.True(accounts.PreviewAllowedFor(7));
        Assert.False(accounts.PreviewAllowedFor(8));
    }

    [Fact]
    public async Task SwitchingUserStopsPreviousBackground()
    {
        var stopped = new List<long>();
        accounts.BackgroundStopped += stopped.Add;
        await Observe(7);
        await Observe(8, "login");
        await Observe(8);
        Assert.Equal([7L], stopped);
        Assert.Equal(8, accounts.BackgroundUserId);
        Assert.False(accounts.PreviewAllowedFor(7));
    }

    [Theory]
    [InlineData("logout")]
    [InlineData("login")]
    [InlineData("unknown")]
    public async Task SessionChangedLocksPreviewBeforeProbeReturns(string reason)
    {
        await Observe(7);
        var pending = new TaskCompletionSource<AccountState>();
        var task = accounts.RefreshAsync(() => pending.Task, reason);
        Assert.False(accounts.PreviewAllowedFor(7));
        Assert.Null(accounts.BackgroundUserId);
        pending.SetResult(new(7));
        await task;
        Assert.True(accounts.PreviewAllowedFor(7));
        Assert.Equal(7, accounts.BackgroundUserId);
    }

    [Fact]
    public async Task ExplicitLogoutStopsBackground()
    {
        await Observe(7);
        await Observe(null, "logout");
        Assert.Null(accounts.ActiveUserId);
        Assert.Null(accounts.BackgroundUserId);
        Assert.Null(new AccountCoordinator(paths).ActiveUserId);
    }

    [Fact]
    public async Task ExpiredSessionKeepsBackgroundButBlocksPreview()
    {
        await Observe(7);
        await Observe(null);
        Assert.Equal(7, accounts.BackgroundUserId);
        Assert.False(accounts.PreviewAllowedFor(7));
    }

    [Fact]
    public async Task SameUserBackRestoresPreview()
    {
        await Observe(7);
        await Observe(null);
        await Observe(7, "login");
        Assert.True(accounts.PreviewAllowedFor(7));
    }

    [Fact]
    public async Task NetworkFailureChangesNothing()
    {
        await Observe(7);
        await accounts.RefreshAsync(() => Task.FromResult(AccountState.Failed));
        Assert.True(accounts.PreviewAllowedFor(7));
    }

    [Fact]
    public async Task FailedLogoutProbeStaysLockedUntilRecheck()
    {
        await Observe(7);
        await accounts.RefreshAsync(() => Task.FromResult(AccountState.Failed), "logout");
        Assert.False(accounts.PreviewAllowedFor(7));
        Assert.Null(accounts.BackgroundUserId);
        await Observe(null);
        Assert.Null(accounts.ActiveUserId);
    }

    [Fact]
    public async Task StaleProbeCannotUnlockPreviousUser()
    {
        await Observe(7);
        var old = new TaskCompletionSource<AccountState>();
        var refresh = accounts.RefreshAsync(() => old.Task);
        await Observe(8, "login");
        old.SetResult(new(7));
        await refresh;
        Assert.Equal(8, accounts.ActiveUserId);
        Assert.False(accounts.PreviewAllowedFor(7));
    }

    [Fact]
    public async Task RestartCanOnlyRestoreBackgroundForBoundUser()
    {
        await Observe(7);
        accounts.Bind(new DeviceCredential(5, "fixture", 7));
        var restarted = new AccountCoordinator(paths);
        Assert.False(restarted.PreviewAllowedFor(7));
        await restarted.RefreshAsync(() => Task.FromResult(new AccountState(null)));
        Assert.Equal(7, restarted.BackgroundUserId);
        Assert.Equal(5, restarted.Credential?.DeviceId);
        await Observe(null, "logout");
        Assert.Null(new AccountCoordinator(paths).BackgroundUserId);
    }

    [Fact]
    public async Task LockedMarkerCannotResumeAfterLogout()
    {
        await Observe(7);
        accounts.Bind(new(5, "fixture", 7));
        string file = Path.Combine(paths.Root, "background-user");
        using (File.Open(file, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            await Observe(null, "logout");
        }
        var restarted = new AccountCoordinator(paths);
        await restarted.RefreshAsync(() => Task.FromResult(new AccountState(null)));
        Assert.Null(restarted.BackgroundUserId);
        Assert.Null(restarted.Credential);
    }

    public void Dispose() => temp.Delete(true);
}
