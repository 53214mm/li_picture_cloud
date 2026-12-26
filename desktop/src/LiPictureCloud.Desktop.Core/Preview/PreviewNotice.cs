namespace LiPictureCloud.Desktop.Core.Preview;

public sealed class PreviewNotice(SynchronizationContext ui, Func<PreviewSource?> current, Action push)
{
    private readonly object gate = new();
    private PreviewSource? previous = current();

    public void OnChanged()
    {
        // Detect each transition now. A fast check can finish before the UI handles suspension.
        lock (gate)
        {
            var next = current();
            if (ReferenceEquals(next, previous)) return;
            previous = next;
        }
        ui.Post(_ => push(), null);
    }
}
