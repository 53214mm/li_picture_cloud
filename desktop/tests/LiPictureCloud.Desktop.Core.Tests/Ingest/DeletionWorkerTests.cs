using System.Net;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public class DeletionWorkerTests : TempFolder
{
    sealed class Handler(int status, string body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken token)
        {
            Assert.Equal(HttpMethod.Delete,request.Method);
            Assert.Null(request.Content);
            Assert.Equal("/api/device/assets/42",request.RequestUri!.PathAndQuery);
            Assert.Equal("Device",request.Headers.Authorization!.Scheme);
            return Task.FromResult(new HttpResponseMessage((HttpStatusCode)status) { Content = new StringContent(body) });
        }
    }

    [Theory]
    [InlineData(204,"",true)]
    [InlineData(404,"{\"code\":40400,\"message\":\"NOT_FOUND\"}",true)]
    [InlineData(404,"missing route",false)]
    [InlineData(404,"{}",false)]
    [InlineData(200,"{\"code\":0,\"data\":{}}",false)]
    public async Task DeletesWithoutBodyAndOnlyAcceptsConfirmedAbsence(int status,string body,bool accepted)
    {
        using var client = new PlatformClient("http://localhost",new Handler(status,body));
        if (accepted) await client.DeleteAssetAsync("test",42,default);
        else await Assert.ThrowsAsync<PlatformApiException>(()=>client.DeleteAssetAsync("test",42,default));
    }

    internal static void Seed(LocalIndex db)
    {
        db.Record("old.png",3,1,"old",1);
        db.Ready("old",42);
        db.RemovePath("old.png");
        db.MarkMissing(1);
        db.ConfirmMissing(32);
    }

    private LocalPaths Paths => new(Core.Config.SiteKey.Dev,Root);
    private readonly DeviceCredential credential = new(1,"test",7);

    [Fact] public async Task RetriesForeverWithBackoff()
    {
        using var db = new LocalIndex(Root);
        Seed(db);
        long now = 100;
        var api = new FakeDevice { Delete = (_,_) => throw new PlatformApiException(HttpStatusCode.ServiceUnavailable,"RETRY_LATER") };
        var worker = new DeletionWorker(db,Paths,credential,api,()=>now);
        foreach (int step in new[]{60,300,300,300,300})
        {
            Assert.True(await worker.StepAsync());
            Assert.False(await worker.StepAsync());
            now += step;
            Assert.Equal(now,db.Find("old")!.NextAttemptAt);
            Assert.Equal("deleting",db.Find("old")!.State);
        }
    }

    [Theory]
    [InlineData(409,"SOURCE_NOT_ACTIVE")]
    [InlineData(401,"DEVICE_REVOKED")]
    public async Task RaisesMatchingEvent(int status,string code)
    {
        using var db = new LocalIndex(Root);
        Seed(db);
        var api = new FakeDevice { Delete = (_,_) => throw new PlatformApiException((HttpStatusCode)status,code) };
        var worker = new DeletionWorker(db,Paths,credential,api);
        int signal = 0;
        worker.SourceInactive += ()=> signal = 409;
        worker.DeviceRevoked += ()=> signal = 401;
        await worker.StepAsync();
        Assert.Equal(status,signal);
        Assert.Equal("deleting",db.Find("old")!.State);
    }

    [Fact] public async Task TimeoutRetainsDeletionForRetry()
    {
        using var db = new LocalIndex(Root);
        Seed(db);
        var api = new FakeDevice { Delete = (_,_)=>throw new TimeoutException() };
        await new DeletionWorker(db,Paths,credential,api,()=>100).StepAsync();
        Assert.Equal(160,db.Find("old")!.NextAttemptAt);
    }

    [Fact] public async Task ProxyUnauthorizedDoesNotWipeLocalData()
    {
        using var db = new LocalIndex(Root);
        Seed(db);
        var api = new FakeDevice { Delete = (_,_) => throw new PlatformApiException(HttpStatusCode.Unauthorized,"INVALID_RESPONSE") };
        var worker = new DeletionWorker(db,Paths,credential,api);
        bool revoked = false;
        worker.DeviceRevoked += ()=>revoked = true;
        await worker.StepAsync();
        Assert.False(revoked);
        Assert.Equal(1,db.Find("old")!.Attempts);
    }

    [Fact] public async Task RunsWhilePausedAndQuotaExhausted()
    {
        using var db = new LocalIndex(Root);
        Seed(db);
        db.SetMeta("sourceStatus","PAUSED");
        db.SetMeta("quotaUntil",long.MaxValue.ToString());
        var thumb = Paths.ThumbFile(7,42);
        Directory.CreateDirectory(Path.GetDirectoryName(thumb)!);
        File.WriteAllText(thumb,"test");
        var api = new FakeDevice();
        Assert.True(await new DeletionWorker(db,Paths,credential,api).StepAsync());
        Assert.Null(db.Find("old"));
        Assert.False(File.Exists(thumb));
    }
}
