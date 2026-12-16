using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;

namespace LiPictureCloud.Desktop.Core.Ingest;

// Account transitions are initiated on the UI thread. Cancel immediately, then await the
// previous runner before opening another connection to the same per-user database.
public sealed class SourceSession : IDisposable
{
    private readonly AccountCoordinator accounts;
    private readonly LocalPaths paths;
    private readonly IDeviceClient client;
    private readonly IImagePreparer preparer;
    public SourceRunner? Current { get; private set; }
    public Task Settled { get; private set; } = Task.CompletedTask;
    public event Action? Changed;

    public SourceSession(LocalPaths paths, AccountCoordinator accounts, IDeviceClient client, IImagePreparer preparer)
    {
        this.paths = paths;
        this.accounts = accounts;
        this.client = client;
        this.preparer = preparer;
        accounts.BackgroundCredentialChanged += Switch;
        Switch(accounts.Credential);
    }

    public void Restart() => Switch(accounts.Credential);

    private void Switch(DeviceCredential? credential)
    {
        var old = Current;
        old?.Stop();
        Current = credential == null ? null : new(paths, credential, client, preparer);
        if (Current != null) Current.Changed += Notify;
        Settled = TransitionAsync(Settled, old, Current);
        Notify();
    }

    private void Notify() => Changed?.Invoke();

    private async Task TransitionAsync(Task previous, SourceRunner? old, SourceRunner? next)
    {
        await previous.ConfigureAwait(false);
        if (old != null)
        {
            old.Changed -= Notify;
            await old.DisposeAsync().ConfigureAwait(false);
        }
        if (next != null && !next.Stopped) await next.StartAsync().ConfigureAwait(false);
    }

    public void Dispose()
    {
        accounts.BackgroundCredentialChanged -= Switch;
        Switch(null);
    }
}
