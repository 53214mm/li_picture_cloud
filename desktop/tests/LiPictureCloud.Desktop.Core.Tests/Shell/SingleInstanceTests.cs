using LiPictureCloud.Desktop.Core.Shell;
using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Tests.Shell;

public class SingleInstanceTests
{
    [Fact]
    public void WindowsSessionsAndSitesHaveIndependentEndpoints()
    {
        string name = SingleInstance.NameFor(SiteKey.Test, 1);
        Assert.Equal(name, SingleInstance.NameFor(SiteKey.Test, 1));
        Assert.NotEqual(name, SingleInstance.NameFor(SiteKey.Test, 2));
        Assert.NotEqual(name, SingleInstance.NameFor(SiteKey.Dev, 1));
    }

    [Fact] public async Task SecondInstanceSignalsFirst()
    {
        string name = "LiPictureCloud.Test." + Guid.NewGuid().ToString("N");
        using var first = SingleInstance.TryAcquire(name)!;
        var signalled = new TaskCompletionSource();
        first.Listen(() => signalled.TrySetResult());
        bool secondGotIt = await Task.Run(() => { using var second = SingleInstance.TryAcquire(name); return second != null; });
        Assert.False(secondGotIt);                       // 第二个拿不到
        await Task.Run(() => SingleInstance.SignalExisting(name));
        await signalled.Task.WaitAsync(TimeSpan.FromSeconds(3));
    }

    [Fact]
    public void ReacquireAfterDisposal()
    {
        string name = "LiPictureCloud.Test." + Guid.NewGuid().ToString("N");
        using (var first = SingleInstance.TryAcquire(name)!)
        {
            first.Listen(() => { });
            Assert.Null(SingleInstance.TryAcquire(name));
        }
        using var next = SingleInstance.TryAcquire(name);
        Assert.NotNull(next);
    }

    [Fact]
    public async Task CanStopListenerFromActivationCallback()
    {
        string name = "LiPictureCloud.Test." + Guid.NewGuid().ToString("N");
        var instance = SingleInstance.TryAcquire(name)!;
        var stopped = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        instance.Listen(() =>
        {
            instance.Dispose();
            stopped.SetResult();
        });
        await Task.Run(() => SingleInstance.SignalExisting(name));
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(4));
    }
}
