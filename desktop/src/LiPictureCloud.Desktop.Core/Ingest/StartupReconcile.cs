using LiPictureCloud.Desktop.Core.Api;

namespace LiPictureCloud.Desktop.Core.Ingest;

public static class StartupReconcile
{
    public static async Task RunAsync(LocalIndex db, IDeviceClient client, string deviceToken, CancellationToken token)
    {
        foreach (var batch in db.PendingHashes().Chunk(500))
        {
            var found = await client.LookupAsync(deviceToken, batch, token);
            foreach (var hash in batch)
            {
                token.ThrowIfCancellationRequested();
                if (found.TryGetValue(hash, out long id) && id > 0) db.Ready(hash, id);
                else db.DiscardAfterLookup(hash);
            }
        }
    }
}
