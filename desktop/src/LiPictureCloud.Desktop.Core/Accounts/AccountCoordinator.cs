using System.Globalization;
using LiPictureCloud.Desktop.Core.Diagnostics;

namespace LiPictureCloud.Desktop.Core.Accounts;

// Calls and continuations run on the window's UI thread. Never trust an identity from page messages.
public sealed class AccountCoordinator
{
    private readonly DeviceCredentialStore store;
    private readonly string marker;
    private readonly string suspended;
    private readonly DesktopLog log;
    private bool verified;
    private bool locked;
    private bool logoutPending;
    private long probeVersion;
    private DeviceCredential? credential;

    public long? ActiveUserId { get; private set; }
    public long? VerifiedUserId => verified && !locked ? ActiveUserId : null;
    public long? BackgroundUserId => locked ? null : ActiveUserId;
    public DeviceCredential? Credential => locked ? null : credential;
    public bool PreviewAllowedFor(long userId) => verified && !locked && ActiveUserId == userId;
    public event Action<long>? BackgroundStopped;
    public event Action<long?>? ActiveUserChanged;
    public event Action<DeviceCredential?>? BackgroundCredentialChanged;
    internal long Generation { get; private set; }

    public AccountCoordinator(LocalPaths paths)
    {
        store = new(paths);
        log = new(paths.Logs);
        marker = Path.Combine(paths.Root, "background-user");
        suspended = marker + ".suspended";
        try
        {
            if (!File.Exists(suspended) && File.Exists(marker) && long.TryParse(File.ReadAllText(marker), NumberStyles.None,
                    CultureInfo.InvariantCulture, out long user) && user > 0 && store.Load(user) is { } saved)
            {
                ActiveUserId = user;
                credential = saved;
                locked = true; // Wait for the first successful observation before resuming.
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            log.Failure(DesktopEvent.AccountStateFailed, ex);
        }
    }

    public async Task RefreshAsync(Func<Task<AccountState>> probe, string? change = null)
    {
        long version = ++probeVersion;
        if (change != null)
        {
            Generation++;
            locked = true;
            BackgroundCredentialChanged?.Invoke(null);
            logoutPending |= change == "logout";
            Remember(null);
            log.Write(DesktopEvent.SessionChanged);
        }
        var result = await probe();
        if (version != probeVersion || result.ProbeFailed) return;
        bool expired = result.UserId is null && !logoutPending;
        long? next = expired ? ActiveUserId : result.UserId;
        bool changed = next != ActiveUserId;
        bool wasLocked = locked;
        if (changed)
        {
            Generation++;
            locked = true;
            if (ActiveUserId is long old) BackgroundStopped?.Invoke(old);
            ActiveUserId = next;
            credential = next is long id ? store.Load(id) : null;
        }
        if (verified && result.UserId == null) Generation++;
        verified = result.UserId != null;
        locked = logoutPending = false;
        if (changed || wasLocked) Remember(credential?.BoundUserId);
        if (changed) ActiveUserChanged?.Invoke(next);
        if (changed || wasLocked) BackgroundCredentialChanged?.Invoke(Credential);
        log.Write(verified ? DesktopEvent.SessionVerified :
            next.HasValue ? DesktopEvent.SessionExpiredBackgroundContinues : DesktopEvent.SignedOut);
    }

    // Protect the credential file and the matching source transition even without a UI context.
    internal object BindingGate { get; } = new();

    public bool Forget(long userId, DeviceCredential expected)
    {
        lock (BindingGate)
        {
            if (Credential != expected || expected.BoundUserId != userId) return false;
            credential = null;
            Generation++;
            Remember(null);
            try { store.Delete(userId); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            { log.Failure(DesktopEvent.AccountStateFailed, e); }
            BackgroundCredentialChanged?.Invoke(null);
            return true;
        }
    }

    public void Bind(DeviceCredential value)
    {
        lock (BindingGate)
        {
            if (!PreviewAllowedFor(value.BoundUserId)) throw new InvalidOperationException();
            store.Save(value.BoundUserId, value);
            credential = value;
            Remember(value.BoundUserId);
            BackgroundCredentialChanged?.Invoke(value);
        }
    }

    private void Remember(long? user)
    {
        try
        {
            if (user == null)
            {
                if (File.Exists(marker))
                {
                    // A lock on the old file must not resurrect a signed-out account on restart.
                    File.WriteAllText(suspended, "");
                    File.Delete(marker);
                    File.Delete(suspended);
                }
                return;
            }
            File.WriteAllText(marker + ".tmp", user.Value.ToString(CultureInfo.InvariantCulture));
            File.Move(marker + ".tmp", marker, true);
            File.Delete(suspended);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            log.Failure(DesktopEvent.AccountStateFailed, ex);
        }
    }
}
