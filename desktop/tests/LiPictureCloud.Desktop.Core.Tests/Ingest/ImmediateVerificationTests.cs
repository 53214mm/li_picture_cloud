using System.Net;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public class ImmediateVerificationTests : TempFolder
{
    private static readonly TimeSpan Hour = TimeSpan.FromHours(1);
    private static readonly TimeSpan Deadline = TimeSpan.FromSeconds(1);
    private static TaskCompletionSource Signal() => new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly FakeDevice api = new();
    private SourceRunner Runner() => new(new LocalPaths(Core.Config.SiteKey.Dev, Root),
        new(1, "fixture", 7), api, api, rootCheck: Hour, meInterval: Hour);

    [Theory, InlineData("ACTIVE"), InlineData("PAUSED"), InlineData(null)]
    public async Task WakesMonitorOrBoundDeviceWithoutSource(string? status)
    {
        var folder = Directory.CreateDirectory(Path.Combine(Root, "images")).FullName;
        if (status != null) api.Source = new(3, folder, status, 0);
        await using var runner = Runner();
        await runner.StartAsync();
        var entered = Signal();
        var applied = Signal();
        string next = status == "PAUSED" ? "ACTIVE" : "PAUSED";
        runner.Changed += () => { if (runner.Status == next) applied.TrySetResult(); };
        api.Me = _ =>
        {
            entered.TrySetResult();
            return Task.FromResult(new DeviceInfo(1, "test", 7, new(3, folder, next, 0)));
        };
        runner.RequestVerify();
        await entered.Task.WaitAsync(Deadline);
        await applied.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(next, runner.Status);
        Assert.Equal(3, runner.SourceId);
    }

    [Theory, InlineData(1), InlineData(20)]
    public async Task WakesBothOfflineWaitsWithoutMultiplyingRequests(int clicks)
    {
        var folder = Path.Combine(Root, "disconnected");
        api.Source = new(3, folder, "ACTIVE", 0);
        var offline = Signal();
        var restoring = Signal();
        var allowRestore = Signal();
        var probe = Signal();
        var rescanned = Signal();
        int calls = 0;
        api.Patching = (status, token) =>
        {
            if (status == "UNAVAILABLE") { offline.TrySetResult(); return Task.CompletedTask; }
            restoring.TrySetResult();
            return allowRestore.Task.WaitAsync(token);
        };
        await using var runner = Runner();
        await runner.StartAsync();
        await offline.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal("UNAVAILABLE", runner.Status);
        Directory.CreateDirectory(folder);
        api.Me = async token =>
        {
            // The first GET and the restore PATCH must both start before either can finish.
            if (Interlocked.Increment(ref calls) == 1)
            {
                probe.TrySetResult();
                await Task.Delay(Timeout.InfiniteTimeSpan, token);
            }
            return new DeviceInfo(1, "test", 7, api.Source);
        };
        runner.Changed += () =>
        {
            if (runner.Status == "ACTIVE" && runner.Scanning) rescanned.TrySetResult();
        };
        for (int i = 0; i < clicks; i++) runner.RequestVerify();
        await Task.WhenAll(probe.Task, restoring.Task).WaitAsync(Deadline);
        Assert.Equal(1, Volatile.Read(ref calls));
        allowRestore.SetResult();
        await rescanned.Task.WaitAsync(TimeSpan.FromSeconds(5));
        runner.Stop();
        Assert.Equal(2, Volatile.Read(ref calls)); // one wake and the normal restart on recovery
        Assert.Equal(["UNAVAILABLE", "ACTIVE"], api.Calls);
    }

    [Fact] public async Task LosingRootDuringExplicitCheckDoesNotLoseTheAuthorizationProbe()
    {
        var folder = Directory.CreateDirectory(Path.Combine(Root, "images")).FullName;
        api.Source = new(3, folder, "ACTIVE", 0);
        var entered = Signal();
        var offline = Signal();
        var replacement = Signal();
        int calls = 0;
        await using var runner = new SourceRunner(new(Core.Config.SiteKey.Dev, Root), new(1, "fixture", 7),
            api, api, rootCheck: TimeSpan.FromMilliseconds(100), meInterval: Hour);
        await runner.StartAsync();
        runner.Changed += () => { if (runner.Status == "UNAVAILABLE") offline.TrySetResult(); };
        api.Me = async token =>
        {
            if (Interlocked.Increment(ref calls) == 1)
            {
                entered.SetResult();
                await Task.Delay(Timeout.InfiniteTimeSpan, token);
            }
            replacement.TrySetResult();
            await Task.Delay(Timeout.InfiniteTimeSpan, token);
            return new DeviceInfo(1, "test", 7);
        };
        runner.RequestVerify();
        await entered.Task.WaitAsync(Deadline);
        Directory.Move(folder, Path.Combine(Root, "gone"));
        await offline.Task.WaitAsync(TimeSpan.FromSeconds(5));
        await replacement.Task.WaitAsync(Deadline);
        Assert.Null(runner.Preview);
        Assert.Equal(2, Volatile.Read(ref calls));
    }

    [Fact] public async Task DisconnectedMonitorDoesNotWaitForOrApplyLateOldDeviceReply()
    {
        var folder = Directory.CreateDirectory(Path.Combine(Root, "images")).FullName;
        api.Source = new(3, folder, "ACTIVE", 0);
        var entered = Signal();
        var cancelled = Signal();
        var rechecked = Signal();
        var stale = new TaskCompletionSource<DeviceInfo>(TaskCreationOptions.RunContinuationsAsynchronously);
        int calls = 0, revoked = 0;
        await using var runner = new SourceRunner(new(Core.Config.SiteKey.Dev, Root), new(1, "fixture", 7),
            api, api, rootCheck: TimeSpan.FromMilliseconds(100), meInterval: Hour);
        await runner.StartAsync();
        runner.DeviceRevoked += () => Interlocked.Increment(ref revoked);
        runner.Changed += () =>
        {
            if (runner.Status == "UNAVAILABLE" && runner.Preview != null) rechecked.TrySetResult();
        };
        api.Me = token =>
        {
            if (Interlocked.Increment(ref calls) == 1)
            {
                token.Register(() => cancelled.TrySetResult());
                entered.SetResult();
                return stale.Task; // A handler may not honor cancellation.
            }
            return Task.FromResult(new DeviceInfo(1, "test", 7, new(3, folder, "UNAVAILABLE", 0)));
        };
        try
        {
            runner.RequestVerify();
            await entered.Task.WaitAsync(Deadline);
            Directory.Move(folder, Path.Combine(Root, "gone"));
            await cancelled.Task.WaitAsync(TimeSpan.FromSeconds(5));
            await rechecked.Task.WaitAsync(Deadline);
            Assert.Equal(2, Volatile.Read(ref calls));
            var fresh = runner.Preview;
            stale.SetResult(new DeviceInfo(9, "old", 8));
            Assert.Same(fresh, runner.Preview);
            Assert.False(runner.Stopped);
            Assert.Equal(0, revoked);
        }
        finally { stale.TrySetCanceled(); }
    }

    [Fact] public async Task OrdinaryDisconnectDoesNotScheduleExtraDeviceQueries()
    {
        var folder = Directory.CreateDirectory(Path.Combine(Root, "images")).FullName;
        api.Source = new(3, folder, "PAUSED", 0);
        var offline = Signal();
        var recovered = Signal();
        int calls = 0;
        api.Me = _ =>
        {
            Interlocked.Increment(ref calls);
            return Task.FromResult(new DeviceInfo(1, "test", 7, api.Source));
        };
        await using var runner = new SourceRunner(new(Core.Config.SiteKey.Dev, Root), new(1, "fixture", 7),
            api, api, rootCheck: TimeSpan.FromMilliseconds(100), meInterval: Hour);
        await runner.StartAsync();
        runner.Changed += () =>
        {
            if (runner.Status == "UNAVAILABLE") offline.TrySetResult();
            if (offline.Task.IsCompleted && runner.Scanning && runner.Status == "PAUSED") recovered.TrySetResult();
        };
        var gone = Path.Combine(Root, "gone");
        Directory.Move(folder, gone);
        await offline.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Directory.Move(gone, folder);
        await recovered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(2, Volatile.Read(ref calls)); // startup and normal restart
        Assert.Equal(["UNAVAILABLE", "PAUSED"], api.Calls);
    }

    [Fact] public async Task TwentyRequestsWhileCheckingScheduleOnlyOneFollowUp()
    {
        var folder = Directory.CreateDirectory(Path.Combine(Root,"images")).FullName;
        api.Source = new(3, folder, "ACTIVE", 0);
        await using var runner = Runner();
        await runner.StartAsync();
        var entered = Signal();
        var release = Signal();
        var applied = Signal();
        int calls = 0;
        api.Me = async token =>
        {
            if (Interlocked.Increment(ref calls) == 1)
            {
                entered.TrySetResult();
                await release.Task.WaitAsync(token);
                return new DeviceInfo(1,"test",7,api.Source);
            }
            return new DeviceInfo(1,"test",7,api.Source with { Status = "PAUSED" });
        };
        runner.Changed += () => { if (runner.Status == "PAUSED") applied.TrySetResult(); };
        runner.RequestVerify();
        await entered.Task.WaitAsync(Deadline);
        for (int i = 1; i < 20; i++) runner.RequestVerify();
        Assert.Equal(1, Volatile.Read(ref calls));
        release.SetResult();
        await applied.Task.WaitAsync(Deadline);
        runner.Stop();
        Assert.Equal(2, Volatile.Read(ref calls));
    }

    [Fact]
    public async Task FailedExplicitCheckRetriesAfterFifteenSecondsAndOnlySuccessRestoresPreview()
    {
        api.Source = new(3, Directory.CreateDirectory(Path.Combine(Root, "images")).FullName, "ACTIVE", 0);
        await using var runner = Runner(); // The normal check is an hour away.
        await runner.StartAsync();
        var old = Assert.IsType<Core.Preview.PreviewSource>(runner.Preview);
        var retry = Signal();
        var complete = Signal();
        var restored = Signal();
        var elapsed = new System.Diagnostics.Stopwatch();
        int calls = 0;
        runner.Changed += () => { if (runner.Preview != null) restored.TrySetResult(); };
        api.Me = async token =>
        {
            if (Interlocked.Increment(ref calls) == 1)
            {
                elapsed.Start();
                throw new HttpRequestException("offline");
            }
            elapsed.Stop();
            retry.TrySetResult();
            await complete.Task.WaitAsync(token);
            return new DeviceInfo(1, "test", 7, api.Source);
        };

        runner.RequestVerify();
        await retry.Task.WaitAsync(TimeSpan.FromSeconds(30));
        Assert.True(elapsed.Elapsed >= TimeSpan.FromSeconds(14.5));
        Assert.Null(runner.Preview);
        Assert.False(restored.Task.IsCompleted);
        complete.SetResult();
        await restored.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.NotSame(old, runner.Preview);
        Assert.NotNull(runner.Preview);
        Assert.Equal(2, calls);
    }

    [Fact]
    public async Task RoutineFailureKeepsTheSamePreviewAndNormalPollingInterval()
    {
        api.Source = new(3, Directory.CreateDirectory(Path.Combine(Root, "images")).FullName, "PAUSED", 0);
        var next = Signal();
        int calls = 0;
        api.Me = async token =>
        {
            switch (Interlocked.Increment(ref calls))
            {
                case 1: break;
                case 2: throw new HttpRequestException("offline");
                default:
                    next.TrySetResult();
                    await Task.Delay(Timeout.InfiniteTimeSpan, token);
                    break;
            }
            return new DeviceInfo(1, "test", 7, api.Source);
        };
        await using var runner = new SourceRunner(new(Core.Config.SiteKey.Dev, Root), new(1, "fixture", 7),
            api, api, meInterval: TimeSpan.FromMilliseconds(200));
        await runner.StartAsync();
        var old = Assert.IsType<Core.Preview.PreviewSource>(runner.Preview);
        await next.Task.WaitAsync(TimeSpan.FromSeconds(5)); // A 15 second retry here would miss this poll.
        Assert.Same(old, runner.Preview);
        Assert.Equal(3, calls);
    }

    [Fact] public async Task ExplicitRequestAlsoWakesInitialNetworkBackoff()
    {
        api.Me = _ => throw new HttpRequestException();
        await using var runner = Runner();
        await runner.StartAsync();
        var entered = Signal();
        api.Me = _ =>
        {
            entered.TrySetResult();
            return Task.FromResult(new DeviceInfo(1, "test", 7));
        };
        runner.RequestVerify();
        await entered.Task.WaitAsync(Deadline);
    }

    [Fact] public async Task OlderSuccessCannotResumePreviewWhileNewVerificationIsPending()
    {
        api.Source = new(3, Directory.CreateDirectory(Path.Combine(Root,"images")).FullName, "PAUSED", 0);
        await using var runner = Runner();
        await runner.StartAsync();
        var old = Assert.IsType<Core.Preview.PreviewSource>(runner.Preview);
        var started = Signal();
        var next = Signal();
        var finish = Signal();
        var resume = Signal();
        var applied = Signal();
        int calls = 0;
        api.Me = async token =>
        {
            if (Interlocked.Increment(ref calls) == 1)
            {
                started.SetResult();
                await finish.Task.WaitAsync(token);
            }
            else
            {
                next.TrySetResult();
                await resume.Task.WaitAsync(token);
            }
            return new DeviceInfo(1, "test", 7, api.Source);
        };
        runner.Changed += () => { if (runner.Preview != null) applied.TrySetResult(); };
        runner.RequestVerify();
        Assert.Null(runner.Preview);
        await started.Task.WaitAsync(Deadline);
        runner.RequestVerify();
        finish.SetResult();
        await next.Task.WaitAsync(Deadline);
        Assert.False(applied.Task.IsCompleted);
        Assert.Null(runner.Preview);
        resume.SetResult();
        await applied.Task.WaitAsync(Deadline);
        Assert.NotNull(runner.Preview);
        Assert.NotSame(old, runner.Preview);
        Assert.Equal(2, calls);
    }

    [Fact] public async Task RoutineCheckKeepsPreviewUntilExplicitRequestInvalidatesItsReply()
    {
        api.Source = new(3, Directory.CreateDirectory(Path.Combine(Root, "images")).FullName, "ACTIVE", 0);
        var first = Signal();
        var second = Signal();
        var release = Signal();
        int calls = 0;
        api.Me = async token =>
        {
            switch (Interlocked.Increment(ref calls))
            {
                case 1: break;
                case 2: first.SetResult(); await release.Task.WaitAsync(token); break;
                default: second.TrySetResult(); await Task.Delay(Timeout.InfiniteTimeSpan, token); break;
            }
            return new DeviceInfo(1, "test", 7, api.Source);
        };
        await using var runner = new SourceRunner(new(Core.Config.SiteKey.Dev, Root), new(1, "fixture", 7),
            api, api, meInterval: TimeSpan.FromMilliseconds(100));
        await runner.StartAsync();
        await first.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.NotNull(runner.Preview);
        runner.RequestVerify();
        Assert.Null(runner.Preview);
        release.SetResult();
        await second.Task.WaitAsync(Deadline);
        Assert.Null(runner.Preview);
    }

    [Fact] public async Task EarlierCheckCannotReopenThePreviousSourceDuringReplacement()
    {
        api.Source = new(3, Directory.CreateDirectory(Path.Combine(Root, "before")).FullName, "PAUSED", 0);
        var replacement = new DeviceSource(4, Directory.CreateDirectory(Path.Combine(Root, "after")).FullName, "ACTIVE", 0);
        await using var runner = Runner();
        await runner.StartAsync();
        var entered = Signal();
        var release = Signal();
        var ready = Signal();
        int calls = 0, oldReopened = 0;
        runner.Changed += () =>
        {
            if (runner.Preview?.SourceId == 3) Interlocked.Increment(ref oldReopened);
            if (runner.Preview?.SourceId == 4) ready.TrySetResult();
        };
        api.Me = async token =>
        {
            if (Interlocked.Increment(ref calls) == 1)
            {
                entered.SetResult();
                await release.Task.WaitAsync(token);
                return new DeviceInfo(1, "test", 7, api.Source);
            }
            return new DeviceInfo(1, "test", 7, replacement);
        };
        runner.RequestVerify();
        await entered.Task.WaitAsync(Deadline);
        runner.RequestVerify();
        release.SetResult();
        await ready.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(0, oldReopened);
        Assert.Equal(replacement.FolderPath, runner.Preview!.Root);
        Assert.Equal(4, runner.SourceId);
    }

    [Theory, InlineData(false), InlineData(true)]
    public async Task StoppedRunnerIgnoresLateResultsAndFurtherRequests(bool revoked)
    {
        api.Source = new(3, Directory.CreateDirectory(Path.Combine(Root, "images")).FullName, "ACTIVE", 0);
        var runner = Runner();
        var entered = Signal();
        var reply = new TaskCompletionSource<DeviceInfo>(TaskCreationOptions.RunContinuationsAsynchronously);
        int calls = 0, events = 0;
        runner.DeviceRevoked += () => Interlocked.Increment(ref events);
        try
        {
            await runner.StartAsync();
            api.Me = _ => { Interlocked.Increment(ref calls); entered.TrySetResult(); return reply.Task; };
            runner.RequestVerify();
            await entered.Task.WaitAsync(Deadline);
            runner.Stop();
            runner.RequestVerify();
            if (revoked)
                reply.SetException(new PlatformApiException(HttpStatusCode.Unauthorized, "DEVICE_REVOKED"));
            else reply.SetResult(new(1, "test", 7, api.Source with { Status = "PAUSED" }));
        }
        finally
        {
            reply.TrySetCanceled();
            await runner.DisposeAsync();
        }
        runner.RequestVerify();
        Assert.Equal(1, calls);
        Assert.Equal(0, events);
        Assert.Equal("ACTIVE", runner.Status);
        Assert.Null(runner.Preview);
    }
}
