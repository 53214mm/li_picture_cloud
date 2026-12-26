using System.Drawing;
using System.Drawing.Imaging;
using System.Security.Cryptography;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Config;
using LiPictureCloud.Desktop.Core.Ingest;
using LiPictureCloud.Desktop.Core.Preview;
using LiPictureCloud.Desktop.Core.Shell;
using LiPictureCloud.Desktop.Core.Tests.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Preview;

public class LocalImageChannelTests : TempFolder, IAsyncLifetime
{
    private const string Site = "http://localhost:5174";
    private const string Origin = LocalImageChannel.Origin;
    private readonly DeviceCredential device = new(1,"fixture",7);
    private readonly LocalPaths paths;
    private readonly AccountCoordinator accounts;
    private readonly LocalIndex db;
    private readonly string folder;
    private readonly string file;
    private readonly string hash;
    private readonly LocalImageChannel channel;
    private readonly PreviewDocument document = new(Site);
    private readonly Maker maker = new();
    private PreviewSource? source;
    private int rechecks;

    private sealed class Maker : IThumbnailMaker
    {
        public Func<Task>? During;
        public int Calls;
        public async Task<byte[]> MakeAsync(byte[] source, CancellationToken token)
        {
            Interlocked.Increment(ref Calls);
            if (During != null) await During();
            return Picture(ImageFormat.Jpeg);
        }
    }

    internal static byte[] Picture(ImageFormat format, int width = 40, int height = 30)
    {
        using var bitmap = new Bitmap(width,height);
        using var stream = new MemoryStream();
        bitmap.Save(stream,format);
        return stream.ToArray();
    }

    public LocalImageChannelTests()
    {
        paths = new(SiteKey.Dev,Root);
        accounts = new(paths);
        db = new(paths.UserDir(7));
        folder = Directory.CreateDirectory(Path.Combine(Root,"pictures")).FullName;
        file = Path.Combine(folder,"a.png");
        var bytes = Picture(ImageFormat.Png);
        File.WriteAllBytes(file,bytes);
        hash = Convert.ToHexStringLower(SHA256.HashData(bytes));
        Record("a.png",bytes,41);
        source = Source();
        channel = new(document,accounts,()=>source,paths,maker);
        document.Start(1);
        document.Complete(1,true,Site + "/");
    }

    private PreviewSource Source(long id = 3) => new(device,id,folder,db,_ => rechecks++);
    private void Record(string name, byte[] bytes, long id)
    {
        string digest = Convert.ToHexStringLower(SHA256.HashData(bytes));
        db.Record(name,bytes.Length,File.GetLastWriteTimeUtc(file).Ticks,digest,1);
        db.Ready(digest,id);
    }

    public async Task InitializeAsync()
    {
        await Login(7);
        accounts.Bind(device);
    }
    private Task Login(long? id) => accounts.RefreshAsync(()=>Task.FromResult(new AccountState(id)),"login");
    public Task DisposeAsync() { db.Dispose(); return Task.CompletedTask; }

    private static PreviewRequest Request(string path = "/original/41") => new("GET",Origin+path,Site,true);
    private async Task<ChannelResponse> Get(PreviewRequest? request = null, CancellationToken token = default)
    {
        ChannelResponse? result = null;
        await channel.HandleAsync(request ?? Request(),r => result = r,token);
        return Assert.IsType<ChannelResponse>(result);
    }

    [Theory]
    [InlineData("POST",Origin+"/thumb/1")]
    [InlineData("GET","http://device.lipicturecloud.local/thumb/1")]
    [InlineData("GET","https://example.org/thumb/1")]
    [InlineData("GET","https://a@device.lipicturecloud.local/thumb/1")]
    [InlineData("GET",Origin+":444/thumb/1")]
    [InlineData("GET",Origin+"/thumb/abc")]
    [InlineData("GET",Origin+"/thumb/0")]
    [InlineData("GET",Origin+"/thumb/01")]
    [InlineData("GET",Origin+"/thumb/1?x=1")]
    [InlineData("GET",Origin+"/thumb/1/../41")]
    [InlineData("GET",Origin+"/original/9223372036854775808")]
    [InlineData("GET",Origin+"/other/1")]
    [InlineData("GET",Origin+"/original/41#id")]
    public void RejectsWrongMethodHostSchemeOrPath(string method,string url) =>
        Assert.False(new PreviewRequest(method,url,Site,true).TryParse(Site,out _,out _));

    [Theory]
    [InlineData("https://other.example",true)]
    [InlineData("",true)]
    [InlineData(Site,false)]
    public async Task RequiresAnonymousPreviewFromSite(string origin,bool purpose) =>
        Assert.Equal(404,(await Get(new("GET",Origin+"/original/41",origin,purpose))).Status);

    [Fact] public async Task OnlyLatestTrustedDocumentMayRead()
    {
        document.Start(2);
        document.Complete(1,true,Site);
        Assert.Equal(404,(await Get()).Status);
        document.Complete(2,true,"https://other.example");
        Assert.Equal(404,(await Get()).Status);
        Assert.Equal(NavigationDecision.Block,new NavigationPolicy(Site).TopLevel(Origin+"/original/41"));
        Assert.Equal(NavigationDecision.Block,new NavigationPolicy(Site).TopLevel("http://device.lipicturecloud.local.:98/a"));
    }

    [Theory] [InlineData(true)] [InlineData(false)]
    public async Task AllResponsesCarryOriginAndNoStore(bool success)
    {
        var response = await Get(Request(success ? "/original/41" : "/original/1"));
        Assert.Equal(success ? 200 : 404,response.Status);
        if (!success) Assert.Null(response.Body);
        string headers = response.Headers(Site);
        Assert.Contains("Access-Control-Allow-Origin: "+Site+"\r\n",headers);
        Assert.Contains("Cache-Control: no-store",headers);
        Assert.Contains("X-Content-Type-Options: nosniff",headers);
        Assert.DoesNotContain("Allow-Credentials",headers);
    }

    [Fact] public async Task LockedOrUnverifiedAccountGets404()
    {
        await accounts.RefreshAsync(()=>Task.FromResult(AccountState.Failed),"logout");
        Assert.Equal(404,(await Get()).Status);
    }

    [Fact] public async Task OtherAccountBackgroundGets404()
    {
        await Login(8);
        accounts.Bind(new(2,"fixture",8));
        Assert.Equal(404,(await Get()).Status);
    }

    [Theory]
    [InlineData("account")] [InlineData("binding")] [InlineData("expiry")]
    [InlineData("source")] [InlineData("revoke")] [InlineData("deleting")] [InlineData("navigation")]
    public async Task GenerationChangeDuringReadGets404(string change)
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        maker.During = () => { entered.TrySetResult(); return release.Task; };
        var pending = Get(Request("/thumb/41"));
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        switch (change)
        {
            case "account": await Login(8); await Login(7); break;
            case "binding": accounts.Bind(new(1,"repaired",7)); break;
            case "expiry": await accounts.RefreshAsync(()=>Task.FromResult(new AccountState(null))); break;
            case "source": source = Source(9); break;
            case "revoke": source!.Invalidate(); break;
            case "deleting": Delete(); break;
            case "navigation": document.Start(2); document.Complete(2,true,Site); break;
        }
        release.SetResult();
        Assert.Equal(404,(await pending).Status);
        Assert.False(File.Exists(paths.ThumbFile(7,41)));
    }

    [Theory, InlineData(false), InlineData(true)]
    public async Task ImmediateReplyCannotOvertakeSuspensionDuringAnOldDelivery(bool stop)
    {
        var api = new FakeDevice { Source = new(3, folder, "PAUSED", 0) };
        await using var runner = new SourceRunner(paths, device, api, api);
        await runner.StartAsync();
        var live = new LocalImageChannel(document, accounts, () => runner.Preview, paths, maker);
        var old = Assert.IsType<PreviewSource>(runner.Preview);
        var delivering = new TaskCompletionSource<int>(TaskCreationOptions.RunContinuationsAsynchronously);
        var firstWasSuspension = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var restored = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var limit = TimeSpan.FromSeconds(5);
        int checks = 0;
        api.Me = _ =>
        {
            Interlocked.Increment(ref checks);
            return Task.FromResult(new Core.Api.DeviceInfo(1, "test", 7, api.Source));
        };
        runner.Changed += () =>
        {
            var current = runner.Preview;
            if (current == old) return;
            firstWasSuspension.TrySetResult(current == null);
            if (current != null) restored.TrySetResult();
        };

        // A real delivery holds the previous capability until the consumer returns.
        using var release = new ManualResetEventSlim();
        var read = Task.Run(() => live.HandleAsync(Request(), response =>
        {
            delivering.TrySetResult(response.Status);
            if (!release.Wait(TimeSpan.FromSeconds(15))) throw new TimeoutException();
        }, default));
        Task verify = Task.CompletedTask;
        try
        {
            Assert.Equal(200, await delivering.Task.WaitAsync(limit));
            verify = Task.Run(runner.RequestVerify);
            Assert.True(await firstWasSuspension.Task.WaitAsync(limit));
            // A second request must coalesce without blocking on the in-progress delivery.
            await Task.Run(runner.RequestVerify).WaitAsync(limit);
            Assert.Null(runner.Preview);
            if (stop) await Task.Run(runner.Stop).WaitAsync(limit);
        }
        finally
        {
            release.Set();
            await Task.WhenAll(read, verify).WaitAsync(limit);
        }
        if (stop)
        {
            Assert.False(restored.Task.IsCompleted);
            Assert.Null(runner.Preview);
            Assert.Equal(0, checks);
            return;
        }
        await restored.Task.WaitAsync(limit);
        Assert.Equal(1, checks);
        Assert.Equal("PAUSED", runner.Status);
        Assert.NotNull(runner.Preview);
        Assert.NotSame(old, runner.Preview);
    }

    [Fact] public async Task RecheckRejectsInFlightAndQueuedThumbnailsEvenAfterFreshSuccess()
    {
        var api = new FakeDevice { Source = new(3, folder, "PAUSED", 0) };
        await using var runner = new SourceRunner(paths, device, api, api);
        await runner.StartAsync();
        var live = new LocalImageChannel(document, accounts, () => runner.Preview, paths, maker);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var restored = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var old = runner.Preview;
        Assert.NotNull(old);
        runner.Changed += () =>
        {
            if (runner.Preview is { } current && current != old) restored.TrySetResult();
        };
        int calls = 0;
        maker.During = () => { if (Interlocked.Increment(ref calls) == 3) entered.SetResult(); return release.Task; };
        async Task<int> Fetch()
        {
            int status = 0;
            await live.HandleAsync(Request("/thumb/41"), r => status = r.Status, default);
            return status;
        }
        var previous = Enumerable.Range(0, 4).Select(_ => Fetch()).ToArray();
        try
        {
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            runner.RequestVerify();
            await restored.Task.WaitAsync(TimeSpan.FromSeconds(5));
        }
        finally { release.TrySetResult(); }
        Assert.All(await Task.WhenAll(previous), status => Assert.Equal(404, status));
        Assert.Equal(3, calls);
        Assert.False(File.Exists(paths.ThumbFile(7, 41)));
        Assert.Equal(200, await Fetch());
    }

    [Fact] public async Task QueuedRequestCannotFollowAccountSwitch()
    {
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int calls = 0;
        maker.During = () => { if (Interlocked.Increment(ref calls)==3) entered.SetResult(); return release.Task; };
        var batch = Enumerable.Range(0,4).Select(_=>Get(Request("/thumb/41"))).ToArray();
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        await Login(8);
        release.SetResult();
        Assert.All(await Task.WhenAll(batch),r=>Assert.Equal(404,r.Status));
        Assert.Equal(3,calls);
    }

    [Fact] public async Task NoSourceGets404() { source = null; Assert.Equal(404,(await Get()).Status); }
    [Fact] public async Task UnknownAssetGets404() => Assert.Equal(404,(await Get(Request("/thumb/42"))).Status);
    private void Delete()
    {
        db.RemovePath("a.png");
        db.MarkMissing(10);
        db.ConfirmMissing(42);
    }
    [Fact] public async Task DeletingAssetGets404()
    {
        Delete();
        Assert.Equal("deleting",db.Find(hash)!.State);
        Assert.Null(db.FindReady(41));
        Assert.Equal(404,(await Get()).Status);
    }

    [Theory] [InlineData("PAUSED")] [InlineData("UNAVAILABLE")] [InlineData("ACTIVE")]
    public async Task ReadableSourceStillPreviews(string status)
    {
        var api = new FakeDevice { Source = new(3,folder,status,1) };
        await using var runner = new SourceRunner(paths,device,api,api);
        if (status=="UNAVAILABLE") Directory.Move(folder,folder+"-away");
        await runner.StartAsync();
        if (status=="UNAVAILABLE") Directory.Move(folder+"-away",folder);
        source = runner.Preview;
        Assert.Equal(200,(await Get()).Status);
        runner.Stop();
        Assert.Equal(404,(await Get()).Status);
    }

    [Fact] public async Task PathEscapingRootGets404()
    {
        File.Move(file,Path.Combine(Root,"outside.png"));
        db.RemovePath("a.png");
        db.Record(@"..\outside.png",1,1,hash,1);
        Assert.Equal(404,(await Get()).Status);
    }

    [Fact] public async Task ReparsePointDirectoryGets404()
    {
        var outside = Directory.CreateDirectory(Path.Combine(Root,"other"));
        File.Move(file,Path.Combine(outside.FullName,"a.png"));
        db.RemovePath("a.png");
        string link = Path.Combine(folder,"link");
        using var process = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("cmd.exe",
            $"/c mklink /J \"{link}\" \"{outside.FullName}\"") { CreateNoWindow=true,UseShellExecute=false })!;
        await process.WaitForExitAsync();
        Assert.Equal(0,process.ExitCode);
        try
        {
            db.Record(@"link\a.png",1,1,hash,1);
            Assert.Equal(404,(await Get()).Status);
        }
        finally { Directory.Delete(link); }
    }

    [Fact] public async Task RootRenamedGets404ThenRecovers()
    {
        Directory.Move(folder,folder+"-gone");
        Assert.Equal(404,(await Get()).Status);
        Directory.Move(folder+"-gone",folder);
        Assert.Equal(200,(await Get()).Status);
    }

    [Theory] [InlineData("locked")] [InlineData("changed")] [InlineData("missing")]
    public async Task FirstReadableCopyIsUsed(string state)
    {
        File.Copy(file,Path.Combine(folder,"b.png"));
        db.Record("b.png",new FileInfo(file).Length,1,hash,1);
        using var held = state=="locked" ? File.Open(file,FileMode.Open,FileAccess.Read,FileShare.None) : null;
        if (state=="changed") File.WriteAllText(file,"changed");
        if (state=="missing") File.Delete(file);
        Assert.Equal(200,(await Get()).Status);
        Assert.Equal(hash,db.FileHash("a.png"));
    }

    [Theory] [InlineData("png")] [InlineData("jpeg")]
    public async Task OriginalReturnsExactBytesAndContentType(string kind)
    {
        var bytes = Picture(kind=="png" ? ImageFormat.Png : ImageFormat.Jpeg);
        var name = "image."+kind;
        File.WriteAllBytes(Path.Combine(folder,name),bytes);
        Record(name,bytes,45);
        var response = await Get(Request("/original/45"));
        Assert.Equal("image/"+kind,response.ContentType);
        Assert.Equal(bytes,response.Body);
    }

    [Fact] public async Task SameContentNewMtimeStillServes()
    {
        File.SetLastWriteTimeUtc(file,DateTime.UtcNow.AddDays(-1));
        Assert.Equal(200,(await Get()).Status);
    }

    [Theory] [InlineData("/original/41")] [InlineData("/thumb/41")]
    public async Task ReplacedContentGets404AndRequestsScan(string path)
    {
        var time = File.GetLastWriteTimeUtc(file);
        var bytes = File.ReadAllBytes(file);
        bytes[^1] ^= 1;
        File.WriteAllBytes(file,bytes);
        File.SetLastWriteTimeUtc(file,time);
        Assert.Equal(404,(await Get(Request(path))).Status);
        Assert.Equal(1,rechecks);
        await new FolderScanner(folder,db,delay:(_,_)=>Task.CompletedTask).UpdateAsync(file);
        Assert.Equal(Convert.ToHexStringLower(SHA256.HashData(bytes)),db.FileHash("a.png"));
    }

    [Fact] public async Task TiffOriginalIsTranscodedToPng()
    {
        var bytes = Picture(ImageFormat.Tiff,9000,90);
        File.WriteAllBytes(Path.Combine(folder,"wide.tiff"),bytes);
        Record("wide.tiff",bytes,42);
        var result = await Get(Request("/original/42"));
        Assert.Equal("image/png",result.ContentType);
        using var bitmap = new Bitmap(new MemoryStream(result.Body!));
        Assert.Equal(new Size(8192,82),bitmap.Size);
    }

    [Fact] public async Task ChangedLogIsThrottledAndDoesNotIdentifyTheFile()
    {
        File.WriteAllText(file,"replaced");
        await Get();
        await Get();
        var lines = Directory.GetFiles(paths.Logs).SelectMany(File.ReadAllLines)
            .Where(line=>line.Contains("preview_failed")).ToArray();
        Assert.EndsWith("preview_failed kind=original reason=changed",Assert.Single(lines));
        Assert.DoesNotContain("a.png",lines[0]);
        Assert.Equal(1,rechecks);
    }

    [Fact] public async Task CorruptOriginalDoesNotEscapeAsImage()
    {
        File.WriteAllBytes(file,[1,2,3]);
        Record("a.png",[1,2,3],46);
        Assert.Equal(404,(await Get(Request("/original/46"))).Status);
    }

    [Fact] public async Task CacheHitSkipsDecoding()
    {
        var first = await Get(Request("/thumb/41"));
        Assert.Equal(200,first.Status);
        Assert.Equal(first.Body,File.ReadAllBytes(paths.ThumbFile(7,41)));
        Assert.Equal(first.Body,(await Get(Request("/thumb/41"))).Body);
        Assert.Equal(1,maker.Calls);
    }

    [Fact] public async Task CorruptCacheRebuildsFromSource()
    {
        await Get(Request("/thumb/41"));
        string cache = paths.ThumbFile(7,41);
        File.WriteAllBytes(cache,Picture(ImageFormat.Jpeg,11,12));
        var next = await Get(Request("/thumb/41"));
        Assert.Equal(2,maker.Calls);
        Assert.Equal(next.Body,File.ReadAllBytes(cache));
    }

    [Fact] public async Task CacheWriteIsAtomic()
    {
        using var cancellation = new CancellationTokenSource();
        maker.During = () => { cancellation.Cancel(); return Task.CompletedTask; };
        Assert.Equal(404,(await Get(Request("/thumb/41"),cancellation.Token)).Status);
        var directory = Path.GetDirectoryName(paths.ThumbFile(7,41))!;
        Assert.False(Directory.Exists(directory) && Directory.EnumerateFiles(directory).Any());
    }

    [Theory] [InlineData(true)] [InlineData(false)]
    public async Task CacheHitButSourceGoneGets404(bool replace)
    {
        Assert.Equal(200,(await Get(Request("/thumb/41"))).Status);
        if (replace)
        {
            var bytes = File.ReadAllBytes(file);
            var time = File.GetLastWriteTimeUtc(file);
            bytes[^1] ^= 1;
            File.WriteAllBytes(file,bytes);
            File.SetLastWriteTimeUtc(file,time);
        }
        else File.Delete(file);
        Assert.Equal(404,(await Get(Request("/thumb/41"))).Status);
        Assert.Equal(1,maker.Calls);
    }

    [Fact] public async Task CacheParentJunctionCannotReadOrWriteOutside()
    {
        string directory = Path.GetDirectoryName(paths.ThumbFile(7,41))!;
        string other = Directory.CreateDirectory(Path.Combine(Root,"outside")).FullName;
        using var process = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("cmd.exe",
            $"/c mklink /J \"{directory}\" \"{other}\"") { CreateNoWindow=true,UseShellExecute=false })!;
        await process.WaitForExitAsync();
        Assert.Equal(0,process.ExitCode);
        try
        {
            await Get(Request("/thumb/41"));
            Assert.Empty(Directory.GetFiles(other));
        }
        finally { Directory.Delete(directory); }
    }

    [Fact] public void ChannelHasNoPlatformDependency() =>
        Assert.DoesNotContain(typeof(LocalImageChannel).GetConstructors().SelectMany(c=>c.GetParameters()),
            p => typeof(Core.Api.IDeviceClient).IsAssignableFrom(p.ParameterType));
}
