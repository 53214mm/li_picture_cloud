using System.Collections.Concurrent;
using LiPictureCloud.Desktop.Core.Ingest;
using LiPictureCloud.Desktop.Core.Preview;
using LiPictureCloud.Desktop.Core.Tests.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Preview;

public class PreviewNoticeTests : TempFolder
{
    private sealed class QueuedUi : SynchronizationContext
    {
        private readonly ConcurrentQueue<Action> work = new();
        public override void Post(SendOrPostCallback callback, object? state)
        {
            Assert.Null(state);
            work.Enqueue(() => callback(null));
        }

        public void Drain()
        {
            while (work.TryDequeue(out var callback)) callback();
        }
    }

    [Theory, InlineData(false), InlineData(true)]
    public void SuspensionAndRecoveryBothNotifyEvenIfTheUiHasNotRunYet(bool delayedUi)
    {
        using var index = new LocalIndex(Root);
        PreviewSource Open() => new(new(1, "fixture", 7), 3, Root, index, _ => { });
        PreviewSource? current = Open();
        var ui = new QueuedUi();
        int pushes = 0;
        var notice = new PreviewNotice(ui, () => current, () => pushes++);

        notice.OnChanged();
        ui.Drain();
        Assert.Equal(0, pushes);

        current = null;
        notice.OnChanged();
        notice.OnChanged();
        Assert.Equal(0, pushes);
        if (!delayedUi)
        {
            ui.Drain();
            Assert.Equal(1, pushes);
        }

        current = Open(); // Same folder and source, new preview capability.
        notice.OnChanged();
        notice.OnChanged();
        ui.Drain();
        Assert.Equal(2, pushes);
    }

    [Theory, InlineData("ACTIVE"), InlineData("PAUSED")]
    public async Task UnchangedFolderStatusStillNotifiesOnBothPreviewChanges(string status)
    {
        var folder = Directory.CreateDirectory(Path.Combine(Root, "images")).FullName;
        var api = new FakeDevice { Source = new(3, folder, status, 0) };
        await using var runner = new SourceRunner(new(Core.Config.SiteKey.Dev, Root), new(1, "fixture", 7), api, api);
        await runner.StartAsync();
        var old = Assert.IsType<PreviewSource>(runner.Preview);
        var ui = new QueuedUi();
        int pushes = 0;
        var notice = new PreviewNotice(ui, () => runner.Preview, () => pushes++);
        var restored = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        runner.Changed += notice.OnChanged;
        runner.Changed += () =>
        {
            if (runner.Preview is { } active && active != old) restored.TrySetResult();
        };
        runner.RequestVerify(); // The fake serves the same device and source immediately.
        await restored.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(status, runner.Status);
        Assert.Equal(0, pushes);
        ui.Drain();
        Assert.Equal(2, pushes);
    }
}
