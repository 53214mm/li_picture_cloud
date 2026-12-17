using System.Net;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;

namespace LiPictureCloud.Desktop.Core.Ingest;

// A single consumer per source, independent of the upload gate.
public sealed class DeletionWorker(LocalIndex db, LocalPaths paths, DeviceCredential credential,
    IDeviceClient client, Func<long>? clock = null)
{
    private readonly Func<long> now = clock ?? (() => DateTimeOffset.UtcNow.ToUnixTimeSeconds());
    public event Action? DeviceRevoked;
    public event Action? SourceInactive;

    public async Task<bool> StepAsync(CancellationToken token = default)
    {
        token.ThrowIfCancellationRequested();
        if (db.ClaimDeletion(now()) is not { AssetId: long id } item) return false;
        try { await client.DeleteAssetAsync(credential.Token, id, token); }
        catch (PlatformApiException e) when (e.StatusCode == HttpStatusCode.Unauthorized)
        {
            DeviceRevoked?.Invoke();
            return false;
        }
        catch (PlatformApiException e) when (e.StatusCode == HttpStatusCode.Conflict && e.Code == "SOURCE_NOT_ACTIVE")
        {
            SourceInactive?.Invoke();
            return false;
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { throw; }
        catch (Exception e) when (e is PlatformApiException or HttpRequestException or IOException
            or OperationCanceledException or InvalidDataException)
        {
            db.DeletionFailed(item.Hash, now() + (item.Attempts == 0 ? 60 : 300));
            return true;
        }
        db.Deleted(item.Hash);
        string thumb = paths.ThumbFile(credential.BoundUserId, id);
        try
        {
            if (ImageFiles.SafeRoot(Path.GetDirectoryName(thumb)!)) File.Delete(thumb);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { /* cache only */ }
        return true;
    }
}
