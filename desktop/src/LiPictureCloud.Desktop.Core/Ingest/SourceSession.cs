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
    public event Action? DeviceRevoked;
    private readonly SynchronizationContext? ui = SynchronizationContext.Current;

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

    public bool RequestVerify()
    {
        // A paired device may have no folder yet. An expired page may not wake a background account.
        if (accounts.Credential is not { } device || !accounts.PreviewAllowedFor(device.BoundUserId) ||
            Current is not { Stopped: false } runner) return false;
        runner.RequestVerify();
        return true;
    }

    internal async Task ClearLocalAsync(DeviceCredential device, SourceRunner runner)
    {
        Task stopped;
        lock (accounts.BindingGate)
        {
            if (Current != runner || accounts.Credential != device) throw new Bridge.BridgeError("ACCOUNT_CHANGED");
            Switch(null);
            stopped = Settled;
        }
        await stopped;
        lock (accounts.BindingGate)
        {
            // An intervening login or re-pair owns the directory now.
            if (Settled != stopped || accounts.Credential != device) throw new Bridge.BridgeError("ACCOUNT_CHANGED");
            try { new AccountWorkspace(paths, device.BoundUserId).ClearIndex(); }
            finally { Restart(); }
        }
    }

    private async Task OnRevokedAsync(SourceRunner runner, DeviceCredential device)
    {
        Task stopped;
        lock (accounts.BindingGate)
        {
            if (Current != runner || accounts.Credential != device) return;
            Switch(null);
            stopped = Settled;
        }
        await stopped;
        lock (accounts.BindingGate)
        {
            if (Settled != stopped || !accounts.Forget(device.BoundUserId, device)) return;
            try { new AccountWorkspace(paths, device.BoundUserId).ClearIndex(); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                new Diagnostics.DesktopLog(paths.Logs).Failure(Diagnostics.DesktopEvent.AccountStateFailed, e);
            }
            DeviceRevoked?.Invoke();
        }
    }

    private void Switch(DeviceCredential? credential)
    {
        var old = Current;
        old?.Stop();
        Current = credential == null ? null : new(paths, credential, client, preparer,
            verifiedGeneration: () => ReferenceEquals(accounts.Credential, credential) &&
                accounts.PreviewAllowedFor(credential.BoundUserId) ? accounts.Generation : null);
        if (Current is { } runner && credential != null)
        {
            runner.Changed += Notify;
            runner.DeviceRevoked += () =>
            {
                if (ui != null) ui.Post(state => _ = OnRevokedAsync(runner, credential), null);
                else _ = Task.Run(() => OnRevokedAsync(runner, credential));
            };
        }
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
