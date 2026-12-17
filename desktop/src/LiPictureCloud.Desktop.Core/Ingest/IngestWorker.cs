using System.Net;
using LiPictureCloud.Desktop.Core.Api;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class IngestWorker
{
    private readonly LocalIndex db;
    private readonly string root;
    private readonly string deviceToken;
    private readonly IDeviceClient client;
    private readonly IImagePreparer preparer;
    private readonly Func<long> now;
    private readonly SemaphoreSlim slots = new(2);
    private volatile bool paused;
    private long quotaUntil;

    public bool OcrUnavailable { get; private set; }
    public long QuotaUntil => Interlocked.Read(ref quotaUntil);
    public event Action? DeviceRevoked;
    public event Action? SourceInactive;
    public event Action<string>? FileChanged;

    public IngestWorker(LocalIndex db, string root, string deviceToken, IDeviceClient client,
        IImagePreparer preparer, Func<long>? clock = null)
    {
        this.db = db;
        this.root = root;
        this.deviceToken = deviceToken;
        this.client = client;
        this.preparer = preparer;
        now = clock ?? (() => DateTimeOffset.UtcNow.ToUnixTimeSeconds());
        long.TryParse(db.Meta("quotaUntil"), out quotaUntil);
    }

    public void Pause() => paused = true;
    public void Resume() => paused = false;
    private bool Blocked => paused || OcrUnavailable || now() < QuotaUntil;

    public async Task<bool> StepAsync(CancellationToken token = default)
    {
        await slots.WaitAsync(token);
        try
        {
            if (Blocked || db.Claim(now()) is not { } item) return false;
            await ProcessAsync(item, token);
            return true;
        }
        finally { slots.Release(); }
    }

    private async Task ProcessAsync(IndexedContent item, CancellationToken token)
    {
        string? path = null;
        try
        {
            if (!ImageFiles.SafeRoot(root)) throw new RootUnavailableException();
            foreach (var relative in db.Paths(item.Hash))
            {
                var candidate = Path.Combine(root, relative);
                if (ImageFiles.CanRead(root, candidate)) { path = candidate; break; }
                if (ImageFiles.Inspect(root, candidate) == ImageFiles.Access.Missing)
                    FileChanged?.Invoke(candidate);
            }
            if (path == null) { db.DiscardOrphan(item); return; }
            var image = await preparer.PrepareAsync(path, item.Hash, token);
            token.ThrowIfCancellationRequested();
            if (Blocked) { db.Requeue(item, 0); return; }
            long id = await client.UploadAssetAsync(deviceToken, item, image, token);
            db.Ready(item.Hash, id, image.Width, image.Height);
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            db.Requeue(item, 0, "NETWORK_ERROR");
            throw;
        }
        catch (PreparationException ex) when (ex.Code == "CHANGED")
        {
            db.RemovePath(Path.GetRelativePath(root, path!));
            db.DiscardOrphan(item);
            FileChanged?.Invoke(path!);
        }
        catch (PreparationException ex) when (ex.Code == "OCR_UNAVAILABLE")
        {
            OcrUnavailable = true;
            db.Requeue(item, 0);
        }
        catch (PreparationException ex) { db.Fail(item.Hash, ex.Code); }
        catch (PlatformApiException ex) { HandlePlatformError(item, ex); }
        catch (RootUnavailableException) { db.Requeue(item, 0); throw; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or HttpRequestException
            or OperationCanceledException or TimeoutException or InvalidDataException)
        {
            Retry(item, ex is OperationCanceledException or TimeoutException ? "TIMEOUT" :
                ex is IOException or UnauthorizedAccessException ? "READ_FAILED" : "NETWORK_ERROR");
        }
    }

    private void HandlePlatformError(IndexedContent item, PlatformApiException ex)
    {
        switch (ex.StatusCode)
        {
            case HttpStatusCode.Unauthorized when ex.DeviceRejected:
                Pause();
                db.Requeue(item, 0);
                DeviceRevoked?.Invoke();
                break;
            case HttpStatusCode.Conflict:
                Pause();
                db.Requeue(item, 0);
                SourceInactive?.Invoke();
                break;
            case HttpStatusCode.TooManyRequests when ex.Code == "QUOTA_EXCEEDED":
                long until = now() + (ex.RetryAfter ?? 60);
                Interlocked.Exchange(ref quotaUntil, until);
                db.SetMeta("quotaUntil", until.ToString(System.Globalization.CultureInfo.InvariantCulture));
                db.Requeue(item, 0);
                break;
            case HttpStatusCode.TooManyRequests:
                db.Requeue(item, now() + (ex.RetryAfter ?? 5) + Random.Shared.Next(4));
                break;
            case HttpStatusCode.RequestEntityTooLarge:
                db.Fail(item.Hash, "TOO_LARGE");
                break;
            case HttpStatusCode.BadRequest:
            case HttpStatusCode.UnprocessableEntity:
                db.Fail(item.Hash, ex.StatusCode == HttpStatusCode.BadRequest ? "BAD_UPLOAD" : "MODEL_REJECTED");
                break;
            default:
                Retry(item, ex.Code);
                break;
        }
    }

    private void Retry(IndexedContent item, string code)
    {
        int attempts = item.Attempts + 1;
        if (attempts >= 3) db.Fail(item.Hash, code, attempts);
        else db.Requeue(item, now() + (attempts == 1 ? 60 : 300), code, attempts);
    }
}
