namespace LiPictureCloud.Desktop.Core.Bridge;

// One UI-thread intent. The receiver must echo the challenge issued after the latest successful navigation.
public sealed class PendingSignal
{
    private bool queued, listening, closed;
    private bool allowed = true;
    private ulong? navigation;
    public string? Challenge { get; private set; }

    public bool Request()
    {
        if (closed || !allowed) return false;
        if (listening) return true;
        queued = true;
        return false;
    }

    public void Start(ulong id,bool trusted)
    {
        navigation = id;
        allowed = trusted && !closed;
        if (!allowed) queued = false;
        Challenge = null;
        listening = false;
    }

    public void Complete(ulong id,bool success)
    {
        if (closed || navigation != id || !allowed) return;
        if (!success) { Start(id,false); return; }
        Challenge ??= Guid.NewGuid().ToString("N");
    }

    public bool Listen(string? challenge)
    {
        if (Challenge == null || challenge != Challenge || closed) return false;
        listening = true;
        bool deliver = queued;
        queued = false;
        return deliver;
    }

    public void Unlisten(string? challenge)
    {
        if (challenge == Challenge) listening = false;
    }

    public void Close()
    {
        closed = true;
        Start(0,false);
    }
}
