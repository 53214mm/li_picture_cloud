using System.Runtime.InteropServices;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop.Core.Tests.Shell;

public class RetryPolicyTests
{
    private static COMException Busy() => new("fixture",unchecked((int)0x8007139F));

    [Fact] public async Task ThirdAttemptSucceeds()
    {
        int attempts = 0;
        var waited = new List<TimeSpan>();
        await RetryPolicy.RunAsync(()=>++attempts < 3 ? throw Busy() : Task.CompletedTask,
            WebViewStartup.IsDataFolderBusy,WebViewStartup.Delays,
            t=>{waited.Add(t); return Task.CompletedTask;});
        Assert.Equal(3,attempts);
        Assert.Equal([TimeSpan.FromSeconds(3),TimeSpan.FromSeconds(3)],waited);
    }

    [Fact] public async Task ThrowsLastFailureAfterFiveAttempts()
    {
        var failures = new List<Exception>();
        var error = await Assert.ThrowsAsync<COMException>(()=>RetryPolicy.RunAsync(
            ()=>{ failures.Add(Busy()); throw failures[^1]; },
            WebViewStartup.IsDataFolderBusy,WebViewStartup.Delays,_=>Task.CompletedTask));
        Assert.Equal(5,failures.Count);
        Assert.Same(failures[^1],error);
    }

    [Fact] public async Task OtherFailuresAreNotRetried()
    {
        var error = new COMException("test",unchecked((int)0x80070005));
        int attempts = 0;
        await Assert.ThrowsAsync<COMException>(()=>RetryPolicy.RunAsync(()=>{ attempts++; throw error; },
            WebViewStartup.IsDataFolderBusy,WebViewStartup.Delays,_=>throw new InvalidOperationException()));
        Assert.Equal(1,attempts);
    }
}
