using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Preview;

// A new capability per runner/source cycle, even if the same account later reopens the folder.
public sealed class PreviewSource(DeviceCredential credential, long sourceId, string root, LocalIndex index,
    Action<string> recheck)
{
    private readonly object gate = new();
    private bool valid = true;
    public string Root => root;
    public long SourceId => sourceId;
    public void Invalidate() { lock (gate) valid = false; }
    internal bool Matches(DeviceCredential? active)
    {
        lock (gate) return valid && sourceId > 0 && ReferenceEquals(credential,active);
    }

    internal LocalAsset? Find(long id)
    {
        lock (gate) return valid ? index.FindReady(id) : null;
    }

    internal void Changed(string relative,string hash)
    {
        lock (gate)
            if (valid && index.ForceRecheck(relative,hash)) recheck(Path.Combine(root,relative));
    }

    internal string? CachedDigest(string hash)
    {
        lock (gate) return valid ? index.Meta("thumb:"+hash) : null;
    }

    internal void RememberDigest(string hash,string digest) => index.SetMeta("thumb:"+hash,digest);

    internal bool Deliver(long id,string hash,string relative,Action action)
    {
        lock (gate) return valid && index.WhileReady(id,hash,relative,action);
    }
}
