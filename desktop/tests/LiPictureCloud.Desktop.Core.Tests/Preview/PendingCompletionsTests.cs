using LiPictureCloud.Desktop.Core.Preview;

namespace LiPictureCloud.Desktop.Core.Tests.Preview;

public class PendingCompletionsTests
{
    [Fact]
    public async Task NormalCompletionEndsOnce()
    {
        var pending = new PendingCompletions<int>();
        int ended = 0;
        await pending.RunAsync(1, () => () => ended++, _ => Task.CompletedTask);
        Assert.Equal(1, ended);
        pending.Dispose();
        Assert.Equal(1, ended);
    }

    [Fact]
    public async Task ClosingEndsAllOutstandingRequestsBeforeWorkersReturn()
    {
        using var pending = new PendingCompletions<int>();
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int[] ended = [0, 0];
        CancellationToken[] tokens = new CancellationToken[2];
        Task Start(int id) => pending.RunAsync(id, () => () => ended[id]++, token =>
        {
            tokens[id] = token;
            return release.Task;
        });

        var workers = Task.WhenAll(Start(0), Start(1));
        Assert.Equal([0, 0], ended);
        pending.Dispose();
        Assert.All(tokens, token => Assert.True(token.IsCancellationRequested));
        Assert.Equal([1, 1], ended);
        release.SetResult();
        await workers;
        Assert.Equal([1, 1], ended);
    }

    [Fact]
    public async Task FailedWorkStillEndsOnce()
    {
        var pending = new PendingCompletions<int>();
        int ended = 0;
        await Assert.ThrowsAsync<IOException>(() => pending.RunAsync(1, () => () => ended++,
            _ => Task.FromException(new IOException())));
        pending.Dispose();
        Assert.Equal(1, ended);
    }

    [Fact]
    public void RepeatedDisposeIsHarmless()
    {
        var pending = new PendingCompletions<int>();
        pending.Dispose();
        pending.Dispose();
    }

    [Fact]
    public async Task ClosedHostKeepsEmpty404WithoutAcquiringDeferralOrStartingWork()
    {
        var pending = new PendingCompletions<int>();
        pending.Dispose();
        var response = ChannelResponse.Missing;
        await pending.RunAsync(1, () => throw new InvalidOperationException(), _ =>
        {
            response = new ChannelResponse(200, "image/png", [1]);
            return Task.CompletedTask;
        });
        Assert.Equal(404, response.Status);
        Assert.Null(response.Body);
    }
}
