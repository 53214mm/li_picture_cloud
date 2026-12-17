using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Preview;

public interface IThumbnailMaker
{
    Task<byte[]> MakeAsync(byte[] source,CancellationToken token);
}

public sealed class LocalImageChannel(PreviewDocument document, AccountCoordinator accounts,
    Func<PreviewSource?> current, LocalPaths paths, IThumbnailMaker? maker = null)
{
    public const string Origin = "https://device.lipicturecloud.local";
    private readonly DesktopLog log = new(paths.Logs);
    private readonly SemaphoreSlim originals = new(2), thumbnails = new(3);
    private int outstanding;

    // Enter and resume on the UI thread. Only immutable input and the synchronized source cross to the worker.
    public async Task HandleAsync(PreviewRequest request,Action<ChannelResponse> respond,CancellationToken token)
    {
        if (!request.TryParse(document.Site,out bool thumb,out long id) || document.Stamp is not {} stamp)
        { respond(ChannelResponse.Missing); return; }
        var generation = accounts.Generation;
        var source = current();
        var device = accounts.Credential;
        if (source == null || !source.Matches(device) || device == null || !accounts.PreviewAllowedFor(device.BoundUserId))
        {
            log.PreviewFailed(thumb,source == null ? "source" : "account");
            respond(ChannelResponse.Missing);
            return;
        }

        bool Current() => document.Stamp == stamp && accounts.Generation == generation
            && accounts.PreviewAllowedFor(device.BoundUserId) && ReferenceEquals(accounts.Credential,device)
            && current() == source && source.Matches(device);
        var slots = thumb ? thumbnails : originals;
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(15));
        bool held = false, delivered = false;
        try
        {
            if (Interlocked.Increment(ref outstanding) > 32) return;
            await slots.WaitAsync(timeout.Token);
            held = true;
            if (!Current()) return;
            var cache = thumb ? paths.ThumbFile(device.BoundUserId,id) : null;
            var result = await Task.Run(()=>ReadAsync(source,id,cache,timeout.Token),timeout.Token);
            if (result == null || timeout.IsCancellationRequested || !Current()) return;
            source.Deliver(id,result.Hash,result.Path,() =>
            {
                bool Authorized() => !timeout.IsCancellationRequested && Current();
                if (!Authorized()) return;
                if (result.NewThumbnail && ThumbnailCache.Publish(cache!,result.Response.Body!,Authorized) is string digest)
                    source.RememberDigest(result.Hash,digest);
                if (!Authorized()) return;
                delivered = true;
                respond(result.Response);
            });
        }
        catch (Exception) when (!delivered) { log.PreviewFailed(thumb,"decode"); }
        finally
        {
            if (held) slots.Release();
            Interlocked.Decrement(ref outstanding);
            if (!delivered) respond(ChannelResponse.Missing);
        }
    }

    private sealed record Result(string Hash,string Path,ChannelResponse Response,bool NewThumbnail = false);

    private async Task<Result?> ReadAsync(PreviewSource source,long id,string? cache,CancellationToken token)
    {
        bool thumb = cache != null;
        var asset = source.Find(id);
        if (asset == null) { log.PreviewFailed(thumb,"missing"); return null; }
        if (!ImageFiles.SafeRoot(source.Root) || !Directory.EnumerateFileSystemEntries(source.Root).Any())
        { log.PreviewFailed(thumb,"root"); return null; }
        bool changed = false;
        foreach (var copy in asset.Copies)
        {
            token.ThrowIfCancellationRequested();
            byte[]? bytes;
            try
            {
                var read = await PreviewFile.ReadAsync(source,copy,asset.Hash,token);
                changed |= read.Changed;
                bytes = read.Bytes;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException) { continue; }
            if (bytes == null) continue;
            if (cache == null) return new(asset.Hash,copy.Relative,await PreviewCodec.OriginalAsync(bytes,token));
            if (ThumbnailCache.Read(cache,source.CachedDigest(asset.Hash)) is {} hit)
                return new(asset.Hash,copy.Relative,new(200,"image/jpeg",hit));
            if (maker == null) return null;
            var jpeg = await maker.MakeAsync(bytes,token);
            return new(asset.Hash,copy.Relative,new(200,"image/jpeg",jpeg),true);
        }
        log.PreviewFailed(thumb,changed ? "changed" : "missing");
        return null;
    }
}
