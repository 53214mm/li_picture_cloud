namespace LiPictureCloud.Desktop.Core.Preview;

// Registration, completion and shutdown all run on the WebView's UI thread.
public sealed class PendingCompletions<TKey> : IDisposable where TKey : notnull
{
    private readonly CancellationTokenSource lifetime = new();
    private readonly Dictionary<TKey, Action> pending = [];

    public async Task RunAsync(TKey key, Func<Action> acquire, Func<CancellationToken, Task> work)
    {
        if (lifetime.IsCancellationRequested || pending.ContainsKey(key)) return;
        pending.Add(key, acquire());
        try { await work(lifetime.Token); }
        finally { Complete(key); }
    }

    private void Complete(TKey key)
    {
        if (!pending.Remove(key, out var finish)) return;
        try { finish(); }
        catch (Exception) when (lifetime.IsCancellationRequested)
        {
            // The renderer can already be gone. Still drain the other deferrals.
        }
    }

    public void Dispose()
    {
        if (lifetime.IsCancellationRequested) return;
        try { lifetime.Cancel(); }
        finally
        {
            foreach (var key in pending.Keys.ToArray()) Complete(key);
            lifetime.Dispose();
        }
    }
}
