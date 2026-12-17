using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Api;

public class PlatformClientTimeoutTests
{
    private sealed class Waiting : HttpMessageHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken token)
        {
            await Task.Delay(Timeout.Infinite,token);
            throw new InvalidOperationException();
        }
    }

    [Fact] public void DefaultsMatchDeviceContract()
    {
        var defaults = PlatformTimeouts.Default;
        Assert.Equal(TimeSpan.FromSeconds(30),defaults.Normal);
        Assert.Equal(TimeSpan.FromSeconds(60),defaults.RemoveSource);
        Assert.Equal(TimeSpan.FromSeconds(120),defaults.Upload);
    }

    [Fact] public async Task ProbeTimesOutBeforeUploadAndSourceRemoval()
    {
        using var api = new PlatformClient("http://localhost",new Waiting(),
            new(TimeSpan.FromMilliseconds(200), TimeSpan.FromSeconds(1),TimeSpan.FromSeconds(2)));
        var probe = api.GetCurrentUserAsync("");
        var item = new IndexedContent("hash","uploading",0,null,0,1,"test.jpg",null);
        var upload = api.UploadAssetAsync("test",item,new([1],1,1,""),default);
        var removal = api.DeleteSourceAsync("test",default);
        await Assert.ThrowsAsync<TimeoutException>(()=>probe);
        Assert.False(upload.IsCompleted);
        Assert.False(removal.IsCompleted);
        await Assert.ThrowsAsync<TimeoutException>(()=>removal);
        Assert.False(upload.IsCompleted);
        await Assert.ThrowsAsync<TimeoutException>(()=>upload);
    }

    [Fact] public async Task CallerCancellationIsNotTimeout()
    {
        using var api = new PlatformClient("http://localhost",new Waiting());
        using var cancel = new CancellationTokenSource();
        var call = api.GetMeAsync("test",cancel.Token);
        cancel.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>call);
    }
}
