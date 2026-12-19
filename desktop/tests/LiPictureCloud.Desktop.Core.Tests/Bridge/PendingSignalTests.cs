using LiPictureCloud.Desktop.Core.Bridge;

namespace LiPictureCloud.Desktop.Core.Tests.Bridge;

public class PendingSignalTests
{
    private readonly PendingSignal signal = new();

    private void Ready(ulong id)
    {
        signal.Start(id,true);
        signal.Complete(id,true);
        signal.Listen(signal.Challenge!);
    }

    [Fact] public void DeliversImmediatelyWhenReady()
    {
        Ready(1);
        Assert.True(signal.Request());
        Assert.False(signal.Listen(signal.Challenge!));
    }

    [Fact] public void QueuesDuringNavigationAndDeliversOnce()
    {
        signal.Start(1,true);
        Assert.False(signal.Request());
        signal.Complete(1,true);
        Assert.True(signal.Listen(signal.Challenge!));
        Assert.False(signal.Listen(signal.Challenge!));
    }

    [Fact] public void CollapsesRepeatedRequests()
    {
        Assert.False(signal.Request());
        Assert.False(signal.Request());
        signal.Start(10,true);
        Assert.False(signal.Request());
        signal.Complete(10,true);
        Assert.True(signal.Listen(signal.Challenge!));
        Assert.False(signal.Listen(signal.Challenge!));
    }

    [Fact] public void DropsOnDisallowedNavigation()
    {
        signal.Request();
        signal.Start(1,false);
        Assert.False(signal.Request());
        signal.Complete(1,true);
        Assert.Null(signal.Challenge);
        signal.Start(2,true);
        signal.Complete(2,true);
        Assert.False(signal.Listen(signal.Challenge!));
    }

    [Fact] public void OldCallbacksCannotConsumeNextNavigation()
    {
        Ready(1);
        string old = signal.Challenge!;
        signal.Start(2,true);
        Assert.False(signal.Request());
        signal.Complete(1,true);
        Assert.Null(signal.Challenge);
        signal.Complete(2,true);
        Assert.False(signal.Listen(old));
        Assert.True(signal.Listen(signal.Challenge!));
    }

    [Fact] public void FailedNavigationOrClosureDiscardsSignal()
    {
        signal.Start(1,true);
        signal.Request();
        signal.Complete(1,false);
        Assert.Null(signal.Challenge);
        signal.Start(2,true);
        signal.Complete(2,true);
        Assert.False(signal.Listen(signal.Challenge!));
        string old = signal.Challenge!;
        signal.Close();
        Assert.False(signal.Request());
        Assert.False(signal.Listen(old));
    }
}
