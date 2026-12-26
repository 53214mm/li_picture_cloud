using System.Text.Json;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public class FailureListTests : TempFolder
{
    [Fact] public void RetryFlagsMatchTheRowsActuallyRequeued()
    {
        using var db = new LocalIndex(Root);
        string[] permanent = ["BAD_UPLOAD", "MODEL_REJECTED", "TOO_LARGE", "DECODE_ERROR"];
        string[] transient = ["TIMEOUT", "NETWORK_ERROR", "READ_FAILED", "RETRY_LATER"];
        foreach (var code in permanent.Concat(transient))
            db.Record(code + ".png", 1, 42, code, 0, code);
        db.Record("waiting.png", 1, 50, "pending", 0);
        db.Record("done.png", 1, 51, "ready", 0);
        db.Ready("ready", 12);

        var result = db.ListFailures();
        Assert.Equal(8, result.Total);
        Assert.Equal(4, result.RetryableTotal);
        Assert.Equal(transient.Order(), result.Items.Where(row => row.Retryable).Select(row => row.Code).Order());
        Assert.Equal(result.RetryableTotal, db.RetryFailed());
        Assert.All(transient, code => Assert.Equal("pending", db.Find(code)!.State));
        var remaining = db.ListFailures();
        Assert.Equal(permanent.Order(), remaining.Items.Select(row => row.Code).Order());
        Assert.Equal(0, remaining.RetryableTotal);
        Assert.Equal(0, db.RetryFailed());
    }

    [Fact] public void OnlyRetryableFailureCanBeOutsideNewestTwoHundred()
    {
        using var db = new LocalIndex(Root);
        db.Record("old.png", 2, 1, "old", 0, "TIMEOUT");
        for (var i = 201; i >= 2; i--)
            db.Record($"{i}.png", 2, i, $"hash{i}", 0, "BAD_UPLOAD");
        var result = db.ListFailures();
        Assert.Equal(201, result.Total);
        Assert.Equal(1, result.RetryableTotal);
        Assert.Equal(Enumerable.Range(2,200).Reverse().Select(i => $"{i}.png"), result.Items.Select(row => row.Name));
        Assert.All(result.Items, row => Assert.False(row.Retryable));
        Assert.Equal(1, db.RetryFailed());
        Assert.Equal("pending", db.Find("old")!.State);
    }

    [Fact] public void DuplicatesUseTheShortestCaseInsensitiveDirectorySuffixPerName()
    {
        using var db = new LocalIndex(Root);
        string[] paths = [
            @"hidden\one\A\images\same.jpg", @"hidden\two\a\Images\SAME.jpg",
            @"hidden\one\b\images\same.jpg", @"hidden\other\same.jpg",
            @"hidden\one\other.jpg", @"hidden\one\batch\poster.png", @"hidden\two\batch\poster.png"
        ];
        for (int i = 0; i < paths.Length; i++) db.Record(paths[i], 1, 100 - i, $"h{i}", 0, "TIMEOUT");
        var result = db.ListFailures();
        Assert.Equal(["same.jpg", "SAME.jpg", "same.jpg", "same.jpg", "other.jpg", "poster.png", "poster.png"],
            result.Items.Select(row => row.Name));
        Assert.Equal([@"one\A\images", @"two\a\Images", @"b\images", "other", null, @"one\batch", @"two\batch"],
            result.Items.Select(row => row.Hint));
        Assert.DoesNotContain("hidden", JsonSerializer.Serialize(result));
    }

    [Fact] public void RootAndNestedCopiesCanBeDistinguishedWithoutTheRootPath()
    {
        using var db = new LocalIndex(Root);
        db.SetSource(1, Root, "ACTIVE");
        db.Record("a.png", 1, 3, "a", 0, "TIMEOUT");
        db.Record("b/a.png", 1, 2, "b", 0, "TIMEOUT");
        db.Record("c/b/a.png", 1, 1, "c", 0, "TIMEOUT");
        var result = db.ListFailures();
        Assert.Equal([".", "b", @"c\b"], result.Items.Select(row => row.Hint));
        Assert.DoesNotContain(Path.GetFileName(Root), JsonSerializer.Serialize(result));
    }

    [Fact] public void AFailedHashCountsOnceAndUsesASurvivingFileName()
    {
        using var db = new LocalIndex(Root);
        db.Record("old.png", 1, 2, "copy", 0, "NETWORK_ERROR");
        db.Record("sub/new.png", 1, 3, "copy", 0);
        var both = db.ListFailures();
        Assert.Equal(1, both.Total);
        Assert.Equal(1, both.RetryableTotal);
        Assert.Single(both.Items);
        db.RemovePath("old.png");
        var remaining = Assert.Single(db.ListFailures().Items);
        Assert.Equal("new.png", remaining.Name);
        Assert.Null(remaining.Hint);
        Assert.Equal(1, db.RetryFailed());
    }

    [Fact] public void DeletedFailuresAreNotListedOrRequeuedButLostResponsesStillReconcile()
    {
        using var db = new LocalIndex(Root);
        db.Record("a.png", 1, 1, "a", 0, "TIMEOUT");
        db.Record("b.png", 1, 2, "b", 0, "READ_FAILED");
        Assert.Equal(2, db.ListFailures().RetryableTotal);
        db.RemovePath("a.png");
        db.RemovePath("b.png");
        var result = db.ListFailures();
        Assert.Empty(result.Items);
        Assert.Equal(0, result.Total);
        Assert.Equal(0, result.RetryableTotal);
        Assert.Equal(0, db.RetryFailed());
        db.MarkMissing(5);
        Assert.Null(db.Find("b"));
        Assert.Equal(["a"], db.PendingHashes());
        Assert.Equal("failed", db.Find("a")!.State);
    }

    [Theory, InlineData(@"C:\other\x.png"), InlineData(@"..\other\x.png"), InlineData(@"\\share\other\x.png")]
    public void NonRelativeIndexEntryNeverExposesAParentHint(string path)
    {
        using var db = new LocalIndex(Root);
        db.Record("x.png", 1, 1, "a", 0, "TIMEOUT");
        db.Record(path, 1, 2, "b", 0, "TIMEOUT");
        Assert.Throws<InvalidDataException>(() => db.ListFailures());
    }

    [Fact] public async Task OnlyTheLocalBridgeReplyContainsTheNames()
    {
        using var db = new LocalIndex(Root);
        db.Record(@"private-a\unique.png", 1, 2, "hash-one", 0, "BAD_UPLOAD");
        db.Record(@"private-b\unique.png", 1, 1, "hash-two", 0, "READ_FAILED");
        var log = new DesktopLog(Path.Combine(Root, "logs"));
        var dispatcher = new BridgeDispatcher(new("http://localhost:5174"), log);
        var list = db.ListFailures();
        dispatcher.RegisterRequest("listFailures", _ => Task.FromResult<object?>(list));
        const string message = """{"id":"req","type":"listFailures","payload":{}}""";
        Assert.Null(await dispatcher.HandleAsync("https://outside.invalid", message));
        var reply = await dispatcher.HandleAsync("http://localhost:5174", message);
        var data = JsonSerializer.Deserialize<JsonElement>(reply!).GetProperty("data");
        Assert.Equal(["items","retryableTotal","total"], data.EnumerateObject().Select(p => p.Name).Order());
        var item = data.GetProperty("items")[0];
        Assert.Equal(["code","hint","name","retryable"], item.EnumerateObject().Select(p => p.Name).Order());
        Assert.Equal("unique.png", item.GetProperty("name").GetString());
        Assert.Equal("private-a", item.GetProperty("hint").GetString());
        Assert.DoesNotContain("hash-one", reply);
        log.Failure(DesktopEvent.HandlerFailed, new IOException(list.Items[0].Name));
        var diagnostic = list + string.Join("", list.Items) +
            string.Concat(Directory.GetFiles(Path.Combine(Root, "logs")).Select(File.ReadAllText));
        Assert.Contains("MessageRejected", diagnostic);
        Assert.Contains("IOException", diagnostic);
        Assert.DoesNotContain("private-", diagnostic);
        Assert.DoesNotContain("unique.png", diagnostic);
    }
}
