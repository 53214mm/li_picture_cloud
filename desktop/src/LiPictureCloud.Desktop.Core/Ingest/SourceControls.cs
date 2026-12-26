using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Api;

namespace LiPictureCloud.Desktop.Core.Ingest;

public interface ISourceControl
{
    string? Status { get; }
    string? Root { get; }
    bool Stopped { get; }
    IndexCounts Counts { get; }
    bool Scanning { get; }
    long QuotaUntil { get; }
    bool OcrUnavailable { get; }
    FailureList ListFailures();
    int RetryFailed();
    void Pause();
    void Resume();
}

public sealed record SourceSnapshot(string? SourceStatus = null, string? Root = null, int Ready = 0,
    int Pending = 0, int Failed = 0, bool Scanning = false, DateTimeOffset? QuotaPausedUntil = null,
    bool OcrUnavailable = false)
{
    public string? Error => OcrUnavailable ? "OCR_UNAVAILABLE" : QuotaPausedUntil != null ? "QUOTA_EXCEEDED" : null;
    public override string ToString() => "SourceSnapshot[redacted]";
}

public sealed class SourceControls(AccountCoordinator accounts, IDeviceClient api, Func<ISourceControl?> current,
    SourceSession? session = null)
{
    private bool updating;
    private ISourceControl? Visible => accounts.Credential is { } credential &&
        accounts.PreviewAllowedFor(credential.BoundUserId) &&
        current() is { Stopped: false, Status: not null } source ? source : null;

    public bool CanToggle => !updating && Visible?.Status is "ACTIVE" or "PAUSED";
    public bool Paused => Visible?.Status == "PAUSED";
    public void RequestVerify() => session?.RequestVerify();

    public SourceSnapshot Status()
    {
        if (Visible is not { } source) return new();
        var counts = source.Counts;
        long until = source.QuotaUntil;
        return new(source.Status, source.Root, counts.Ready, counts.Pending, counts.Failed, source.Scanning,
            until > DateTimeOffset.UtcNow.ToUnixTimeSeconds() ? DateTimeOffset.FromUnixTimeSeconds(until) : null,
            source.OcrUnavailable);
    }

    public FailureList ListFailures()
    {
        if (Visible is not { } source) throw new BridgeError("SOURCE_NOT_ACTIVE");
        var list = source.ListFailures();
        return ReferenceEquals(source, Visible) ? list : throw new BridgeError("SOURCE_NOT_ACTIVE");
    }

    public int RetryFailed() => Visible?.RetryFailed() ?? throw new BridgeError("SOURCE_NOT_ACTIVE");

    public async Task RemoveSourceAsync(CancellationToken token = default)
    {
        if (updating || session == null || Visible is not SourceRunner source ||
            accounts.Credential is not { } credential || source.SourceId is not long sourceId)
            throw new BridgeError("SOURCE_NOT_ACTIVE");
        long generation = accounts.Generation;
        updating = true;
        try
        {
            await api.DeleteSourceAsync(credential.Token, token);
            token.ThrowIfCancellationRequested();
            if (generation != accounts.Generation || credential != accounts.Credential ||
                !ReferenceEquals(source,Visible) || source.SourceId != sourceId)
                throw new BridgeError("ACCOUNT_CHANGED");
            await session.ClearLocalAsync(credential, source);
        }
        catch (PlatformApiException e) { throw new BridgeError(e.Code); }
        catch (Exception e) when (e is HttpRequestException or TimeoutException or IOException or UnauthorizedAccessException)
        { throw new BridgeError("RETRY_LATER"); }
        finally { updating = false; }
    }

    public async Task SetPausedAsync(bool pause, CancellationToken token = default)
    {
        if (!CanToggle || Visible is not { } source || accounts.Credential is not { } credential)
            throw new BridgeError("SOURCE_NOT_ACTIVE");
        if (Paused == pause) return;
        long generation = accounts.Generation;
        long? sourceId = (source as SourceRunner)?.SourceId;
        updating = true;
        try
        {
            await api.PatchSourceAsync(credential.Token, pause ? "PAUSED" : "ACTIVE", token);
            token.ThrowIfCancellationRequested();
            if (!ReferenceEquals(Visible, source) || generation != accounts.Generation ||
                sourceId != (source as SourceRunner)?.SourceId) throw new BridgeError("ACCOUNT_CHANGED");
            if (pause) source.Pause();
            else source.Resume();
        }
        catch (PlatformApiException e) { throw new BridgeError(e.Code); }
        finally { updating = false; }
    }
}
