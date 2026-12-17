using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public class DeletionRulesTests : TempFolder
{
    long now = 100;
    private string Pictures => Directory.CreateDirectory(Path.Combine(Root, "images")).FullName;
    private FolderScanner Scanner(LocalIndex db) => new(Pictures, db, clock: () => now,
        delay: (_,_) => Task.CompletedTask, log: new(Path.Combine(Root, "logs")));
    private string Create(string name, string body = "abc") => FileAt("images/" + name,body);
    private const string Hash = FileHasherTests.Digest;

    private async Task<string> Seed(LocalIndex db)
    {
        string file = Create("a.png");
        await Scanner(db).ScanAndConfirmAsync();
        db.Ready(Hash, 10);
        return file;
    }

    [Theory]
    [InlineData("b.png")]
    [InlineData("sub/b.png")]
    public async Task RenameOrMoveKeepsContentAndClearsMissing(string dest)
    {
        using var db = new LocalIndex(Root);
        var file = await Seed(db);
        var target = Path.Combine(Pictures, dest);
        Directory.CreateDirectory(Path.GetDirectoryName(target)!);
        File.Move(file, target);
        await Scanner(db).UpdateAsync(file);
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Null(db.Find(Hash)!.MissingSince);
        Assert.Equal(10,db.Find(Hash)!.AssetId);
        Assert.Equal([Path.GetRelativePath(Pictures,target)], db.Paths(Hash));
    }

    [Fact] public async Task DeletingOneOfTwoCopiesKeepsContent()
    {
        using var db = new LocalIndex(Root);
        var file = await Seed(db);
        Create("b.png");
        await Scanner(db).ScanAndConfirmAsync();
        File.Delete(file);
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Null(db.Find(Hash)!.MissingSince);
        Assert.Equal(["b.png"],db.Paths(Hash));
    }

    [Fact] public async Task LastCopyNeedsScanThirtySecondsLater()
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Equal(100,db.Find(Hash)!.MissingSince);
        now = 129;
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Equal("ready",db.Find(Hash)!.State);
        now = 131;
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Equal(Hash,db.ClaimDeletion(now)!.Hash);
        Assert.Equal(new IndexCounts(0,0,0),db.Counts());
    }

    [Fact] public async Task RestoredWithinGraceCancelsDeletion()
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        await Scanner(db).ScanAndConfirmAsync();
        now += 20;
        Create("other.png");
        await Scanner(db).UpdateAsync(Path.Combine(Pictures,"other.png"));
        now += 11;
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Null(db.Find(Hash)!.MissingSince);
        Assert.Null(db.ClaimDeletion(now));
    }

    [Fact] public async Task RestoredDuringDeletionBecomesPending()
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        await Scanner(db).ScanAndConfirmAsync();
        now += 31;
        await Scanner(db).ScanAndConfirmAsync();
        Create("new.png");
        await Scanner(db).ScanAndConfirmAsync();
        db.Deleted(Hash);
        Assert.Equal("pending",db.Find(Hash)!.State);
        Assert.Null(db.Find(Hash)!.AssetId);
        Assert.Null(db.Find(Hash)!.MissingSince);
        Assert.Equal("new.png",db.Find(Hash)!.FileName);
    }

    [Fact] public void PendingAndFailedWithoutPathsAreDropped()
    {
        using var db = new LocalIndex(Root);
        db.Record("a.png",1,2,"a",1);
        db.Record("b.png",1,2,"oversize:b",1,"TOO_LARGE");
        db.RemovePath("a.png");
        db.RemovePath("b.png");
        db.MarkMissing(now);
        Assert.Null(db.Find("a"));
        Assert.Null(db.Find("oversize:b"));
    }

    [Theory]
    [InlineData(25,15,true)]
    [InlineData(20,10,false)]
    [InlineData(10,6,false)]
    public async Task MassMissingIsHeldOnlyAboveThreshold(int count,int removed,bool held)
    {
        using var db = new LocalIndex(Root);
        var files = Enumerable.Range(0,count).Select(i=>Create($"{i}.png",i.ToString())).ToList();
        var scan = Scanner(db);
        await scan.ScanAndConfirmAsync();
        foreach (var path in files.Take(removed)) File.Delete(path);
        if (held)
        {
            foreach (var path in files.Take(removed)) Assert.True(await scan.UpdateAsync(path));
            Assert.Equal(ScanOutcome.Held,await scan.ScanAndConfirmAsync());
            Assert.Equal(count,db.FileCount);
            now += 60;
        }
        Assert.Equal(ScanOutcome.Removed,await scan.ScanAndConfirmAsync());
        Assert.Equal(count-removed,db.FileCount);
    }

    [Fact] public async Task MassMissingClearedWhenFilesReturn()
    {
        using var db = new LocalIndex(Root);
        for (int i=0;i<25;i++) Create($"sub/{i}.png");
        var scan = Scanner(db);
        await scan.ScanAndConfirmAsync();
        Directory.Move(Path.Combine(Pictures,"sub"),Path.Combine(Root,"hold"));
        Assert.Equal(ScanOutcome.Held,await scan.ScanAndConfirmAsync());
        now += 10;
        Assert.Equal(ScanOutcome.Held,await scan.ScanAndConfirmAsync());
        Directory.Move(Path.Combine(Root,"hold"),Path.Combine(Pictures,"sub"));
        Assert.Equal(ScanOutcome.Removed,await scan.ScanAndConfirmAsync());
        Assert.Null(db.Meta("massMissingRound"));
        Assert.Equal(25,db.FileCount);
    }

    [Theory]
    [InlineData(600)]
    [InlineData(660)]
    public async Task LockedUnknownFileCannotBlockOtherDeletionsForever(int elapsed)
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        await Scanner(db).ScanAndConfirmAsync();
        using var locked = File.Open(Create("unrelated.png", "other"), FileMode.Open, FileAccess.Read, FileShare.None);
        long first = now += 31;
        await Scanner(db).ScanAndConfirmAsync();
        now = first + 9 * 60;
        var scan = Scanner(db);
        await scan.ScanAndConfirmAsync();
        Assert.True(scan.ConfirmationDeferred);
        Assert.Equal(first + 600, db.ConfirmationDeadline);
        Assert.False(Directory.Exists(Path.Combine(Root, "logs")));
        Assert.Null(db.ClaimDeletion(now));

        now = first + elapsed;
        await scan.ScanAndConfirmAsync();
        Assert.Equal(10, db.ClaimDeletion(now)?.AssetId);
        Assert.False(scan.ConfirmationDeferred);
        Assert.Null(db.Meta("confirmDeferredSince"));
        await scan.ScanAndConfirmAsync();
        Assert.False(scan.ConfirmationDeferred);
        string log = Assert.Single(Directory.GetFiles(Path.Combine(Root, "logs")));
        Assert.Matches(@"^\d{2}:\d{2}:\d{2}\.\d{3} confirm_deferral_expired count=1$",
            Assert.Single(File.ReadAllLines(log)));
    }

    [Fact] public async Task ClearingTheLockResetsTheDeferralBeforeExpiry()
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        await Scanner(db).ScanAndConfirmAsync();
        using (File.Open(Create("unknown.png", "other"), FileMode.Open, FileAccess.Read, FileShare.None))
        {
            now += 31;
            await Scanner(db).ScanAndConfirmAsync();
            Assert.Equal("131", db.Meta("confirmDeferredSince"));
            now += 60;
            await Scanner(db).ScanAndConfirmAsync();
            Assert.Equal("131", db.Meta("confirmDeferredSince"));
        }
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Null(db.Meta("confirmDeferredSince"));
        Assert.Equal(10, db.ClaimDeletion(now)?.AssetId);
    }

    [Fact] public async Task RestorationEventClearsDeferralEvenWithAnotherUnreadableFile()
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        await Scanner(db).ScanAndConfirmAsync();
        using var locked = File.Open(Create("unrelated.png", "other"), FileMode.Open, FileAccess.Read, FileShare.None);
        now += 31;
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Equal("131", db.Meta("confirmDeferredSince"));
        await Scanner(db).UpdateAsync(Create("restored.png"));
        Assert.Null(db.Meta("confirmDeferredSince"));
        Assert.Null(db.NextConfirmation);
    }

    [Fact] public async Task RestoredButLockedDuringConfirmationDoesNotDelete()
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        await Scanner(db).ScanAndConfirmAsync();
        var restored = Create("restored.png");
        now += 31;
        using (File.Open(restored,FileMode.Open,FileAccess.ReadWrite,FileShare.None))
            await Scanner(db).ScanAndConfirmAsync();
        Assert.Null(db.ClaimDeletion(now));
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Null(db.Find(Hash)!.MissingSince);
        Assert.Equal(10,db.Find(Hash)!.AssetId);
    }

    [Fact] public async Task LostUploadResponseRequiresLookupBeforeDiscardingLastCopy()
    {
        using var db = new LocalIndex(Root);
        var file = Create("a.png");
        await Scanner(db).ScanAndConfirmAsync();
        var api = new FakeDevice
        {
            Upload = (_,_) => throw new HttpRequestException(),
            Lookup = _ => new() { [Hash] = 12 }
        };
        await new IngestWorker(db,Pictures,"test",api,api,()=>now).StepAsync();
        File.Delete(file);
        await Scanner(db).UpdateAsync(file);
        await Scanner(db).ScanAndConfirmAsync();
        await StartupReconcile.RunAsync(db,api,"test",default);
        Assert.Equal(12,db.Find(Hash)?.AssetId);
        db.MarkMissing(now);
        now += 31;
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Equal(12,db.ClaimDeletion(now)?.AssetId);
    }

    [Fact] public async Task LockedFileIsNotMissing()
    {
        using var db = new LocalIndex(Root);
        var file = await Seed(db);
        File.AppendAllText(file,"changed");
        using var held = File.Open(file,FileMode.Open,FileAccess.ReadWrite,FileShare.None);
        await Scanner(db).ScanAndConfirmAsync();
        Assert.Equal(Hash,db.FileHash("a.png"));
        Assert.Null(db.Find(Hash)!.MissingSince);
    }

    [Fact] public async Task ExcludedKnownSubfolderIsNotMissing()
    {
        using var db = new LocalIndex(Root);
        Create("sub/a.png");
        var scan = Scanner(db);
        await scan.ScanAndConfirmAsync();
        db.Ready(Hash,10);
        File.SetAttributes(Path.Combine(Pictures,"sub"),FileAttributes.Hidden);
        await scan.ScanAndConfirmAsync();
        Assert.Single(db.Paths(Hash));
        Assert.Null(db.Find(Hash)!.MissingSince);
    }

    [Fact] public async Task UnavailableRootMakesNoDecision()
    {
        using var db = new LocalIndex(Root);
        File.Delete(await Seed(db));
        Create("other.png");
        var root = Pictures;
        var scan = new FolderScanner(root,db,(_,_)=>{
            Directory.Move(root,Path.Combine(Root,"gone"));
            return Task.FromResult("other");
        }, () => now, (_,_)=>Task.CompletedTask);
        await Assert.ThrowsAsync<RootUnavailableException>(()=>scan.ScanAndConfirmAsync());
        Assert.Single(db.Paths(Hash));
        Assert.Null(db.Find(Hash)!.MissingSince);
    }

    [Fact] public void ScanStartControlsConfirmationAndDifferentDeadlinesAreRetained()
    {
        using var db = new LocalIndex(Root);
        foreach (var h in new[]{"a","b"})
        {
            db.Record(h,1,1,h,1);
            db.Ready(h,1);
            db.RemovePath(h);
            db.MarkMissing(now);
            now += 10;
        }
        Assert.Equal(131,db.NextConfirmation);
        Assert.Equal(0,db.ConfirmMissing(129));
        Assert.Equal(1,db.ConfirmMissing(130));
        Assert.Equal(141,db.NextConfirmation);
    }

    [Fact] public void RequestScanAfterKeepsEarliest()
    {
        var clock = new TestTime();
        using var watcher = new FolderWatcher(Root,clock);
        watcher.RequestScanAfter(TimeSpan.FromSeconds(60));
        watcher.RequestScanAfter(TimeSpan.FromSeconds(31));
        watcher.RequestScanAfter(TimeSpan.FromSeconds(90));
        Assert.Equal(TimeSpan.FromSeconds(31),clock.Due);
    }

    sealed class TestTime : TimeProvider, ITimer
    {
        public TimeSpan Due { get; private set; }
        public override DateTimeOffset GetUtcNow() => DateTimeOffset.UnixEpoch;
        public override ITimer CreateTimer(TimerCallback call, object? state,TimeSpan due,TimeSpan period)
        { Due = due; return this; }
        public bool Change(TimeSpan due,TimeSpan period) { Due = due; return true; }
        public void Dispose() { }
        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}
