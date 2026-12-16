using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public abstract class TempFolder : IDisposable
{
    protected readonly string Root = Directory.CreateTempSubdirectory().FullName;
    protected string FileAt(string name, string body = "abc")
    {
        string path = Path.Combine(Root, name);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllText(path, body);
        return path;
    }

    public void Dispose() => Directory.Delete(Root, true);
}

public class LocalIndexTests : TempFolder
{
    [Fact] public void CreatesSchemaAndMeta()
    {
        using var db = new LocalIndex(Root);
        db.SetSource(3, Root, "ACTIVE");
        Assert.Equal("1", db.Meta("schemaVersion"));
        Assert.Equal("3", db.Meta("sourceId"));
        Assert.Equal(Root, db.Meta("root"));
        Assert.True(File.Exists(Path.Combine(Root, "index.db")));
    }

    [Fact] public void UploadingIsResetToPendingOnReopen()
    {
        using (var db = new LocalIndex(Root))
        {
            db.Record("a.png", 2, 3, "hash", 1);
            Assert.NotNull(db.Claim(0));
            Assert.Equal("uploading", db.Find("hash")!.State);
        }
        using var reopened = new LocalIndex(Root);
        Assert.Equal("pending", reopened.Find("hash")!.State);
    }

    [Fact] public void CountsByState()
    {
        using var db = new LocalIndex(Root);
        for (int i = 0; i < 5; i++) db.Record($"{i}.png", 3, i, $"h{i}", 1);
        db.Ready("h1", 7);
        db.Ready("h2", 8);
        db.Fail("h3", "BAD_UPLOAD");
        Assert.NotNull(db.Claim(0));
        Assert.Equal(new IndexCounts(2, 2, 1), db.Counts());
    }

    [Fact] public void PathIsCaseInsensitive()
    {
        using var db = new LocalIndex(Root);
        db.Record(@"A\b.png", 2, 3, "one", 1);
        db.Record(@"a\B.PNG", 3, 4, "two", 2);
        Assert.Empty(db.Paths("one"));
        Assert.Single(db.Paths("two"));
    }
}

public class FolderScannerTests : TempFolder
{
    [Fact] public async Task FindsImagesRecursivelyAndIgnoresOthers()
    {
        for (int i = 0; i < 28; i++) FileAt($"sub/{i}.png", i.ToString());
        FileAt("q.JPG"); FileAt("q.webp", "web"); FileAt("x.txt", "ignore");
        using var db = new LocalIndex(Root);
        await new FolderScanner(Root, db).ScanAsync();
        Assert.Equal(30, db.Counts().Pending);
    }

    [Fact] public async Task UnchangedFilesAreNotRehashed()
    {
        FileAt("test.png");
        using var db = new LocalIndex(Root);
        int hashes = 0;
        var scan = new FolderScanner(Root, db, (path, ct) => { hashes++; return FileHasher.HashAsync(path, ct); });
        await scan.ScanAsync();
        await scan.ScanAsync();
        Assert.Equal(1, hashes);
    }

    [Fact] public async Task SameContentTwoPathsIsOneContent()
    {
        FileAt("a.png"); FileAt("b.png");
        using var db = new LocalIndex(Root);
        await new FolderScanner(Root, db).ScanAsync();
        Assert.Equal(1, db.Counts().Pending);
        Assert.Equal(2, db.Paths(FileHasherTests.Digest).Count);
    }

    [Fact] public async Task MissingFileRemovesPathOnly()
    {
        string path = FileAt("a.png");
        using var db = new LocalIndex(Root);
        var scanner = new FolderScanner(Root, db);
        await scanner.ScanAsync();
        File.Delete(path);
        await scanner.ScanAsync();
        Assert.Empty(db.Paths(FileHasherTests.Digest));
        Assert.NotNull(db.Find(FileHasherTests.Digest));
    }

    [Fact] public async Task SkipsHiddenAndReparsePoints()
    {
        File.SetAttributes(FileAt("hidden.png"), FileAttributes.Hidden);
        var outside = Directory.CreateTempSubdirectory();
        var link = Path.Combine(Root, "link");
        try
        {
            File.WriteAllText(Path.Combine(outside.FullName, "outside.png"), "test");
            using var cmd = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(
                "cmd.exe", $"/c mklink /J \"{link}\" \"{outside.FullName}\"") { CreateNoWindow = true, UseShellExecute = false })!;
            await cmd.WaitForExitAsync();
            Assert.Equal(0, cmd.ExitCode);
            using var db = new LocalIndex(Root);
            var scanner = new FolderScanner(Root, db);
            await scanner.ScanAsync();
            await scanner.UpdateAsync(Path.Combine(link, "outside.png"));
            Assert.Equal(0, db.Counts().Pending);
        }
        finally
        {
            if (Directory.Exists(link)) Directory.Delete(link);
            outside.Delete(true);
        }
    }

    [Fact] public async Task MissingRootThrowsRootUnavailable()
    {
        using var db = new LocalIndex(Root);
        await Assert.ThrowsAsync<RootUnavailableException>(() => new FolderScanner(Path.Combine(Root, "gone"), db).ScanAsync());
    }

    [Fact] public async Task OversizedFileIsFailedWithoutReading()
    {
        using (var file = File.Create(Path.Combine(Root, "big.tif"))) file.SetLength(51L << 20);
        using var db = new LocalIndex(Root);
        await new FolderScanner(Root, db, (_, _) => throw new Exception()).ScanAsync();
        Assert.Equal(1, db.Counts().Failed);
        Assert.Equal("TOO_LARGE", db.Find(db.FileHash("big.tif")!)!.Error);
    }
}

public class FileHasherTests : TempFolder
{
    internal const string Digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    [Fact] public async Task KnownDigest() => Assert.Equal(Digest, await FileHasher.HashAsync(FileAt("a")));
    [Fact] public async Task CanHashFileOpenedForWriteByOthers()
    {
        var path = FileAt("a");
        using var writer = File.Open(path, FileMode.Open, FileAccess.Write, FileShare.Read);
        Assert.Equal(Digest, await FileHasher.HashAsync(path));
    }
}

public class StabilityGateTests : TempFolder
{
    [Fact] public async Task WaitsUntilFileStopsGrowing()
    {
        var path = FileAt("a");
        int elapsed = 0;
        var gate = new StabilityGate((ms, _) =>
        {
            Assert.Equal(500, ms);
            elapsed += ms;
            if (elapsed <= 1500) File.AppendAllText(path, "a");
            return Task.CompletedTask;
        });
        Assert.True(await gate.WaitAsync(path));
        Assert.Equal(1500 + 2000, elapsed);
    }

    [Fact] public async Task GivesUpAfterThirtySeconds()
    {
        var path = FileAt("a");
        int elapsed = 0;
        var gate = new StabilityGate((ms, _) => { elapsed += ms; File.AppendAllText(path, "x"); return Task.CompletedTask; });
        Assert.False(await gate.WaitAsync(path));
        Assert.Equal(30000, elapsed);
    }
}

public class FolderWatcherTests : TempFolder
{
    [Trait("Category", "FileSystem")]
    [Fact] public async Task NewFileIsReported()
    {
        using var watcher = new FolderWatcher(Root);
        var next = watcher.NextAsync(default);
        var path = FileAt("a.png");
        Assert.Contains(path, (await next.WaitAsync(TimeSpan.FromSeconds(2)))!);
    }

    [Trait("Category", "FileSystem")]
    [Fact] public async Task RenameIsReportedAsNewPath()
    {
        var old = FileAt("old.png");
        using var watcher = new FolderWatcher(Root);
        var next = watcher.NextAsync(default);
        var path = Path.Combine(Root, "new.png");
        File.Move(old, path);
        Assert.Contains(path, (await next.WaitAsync(TimeSpan.FromSeconds(2)))!);
    }

    [Fact] public async Task OverflowRequestsFullScan()
    {
        using var watcher = new FolderWatcher(Root);
        watcher.RequestScan();
        Assert.Null(await watcher.NextAsync(default));
    }
}
