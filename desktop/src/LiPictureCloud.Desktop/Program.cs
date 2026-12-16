using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Config;
using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop;

internal static class Program
{
    [STAThread]
    private static void Main(string[] args)
    {
        ApplicationConfiguration.Initialize();
#if DEBUG
        const bool debug = true;
#else
        const bool debug = false;
#endif
        DesktopOptions options;
        try { options = DesktopOptions.Parse(args, debug); }
        catch (ArgumentException ex)
        {
            MessageBox.Show(ex.Message, "LiPictureCloud");
            return;
        }

        var paths = new LocalPaths(options.Site);
        var log = new DesktopLog(paths.Logs);
        string name = $"LiPictureCloud.Desktop.{options.Site}";
        using var instance = SingleInstance.TryAcquire(name);
        if (instance == null)
        {
            try { SingleInstance.SignalExisting(name); }
            catch (Exception ex) when (ex is IOException or TimeoutException or UnauthorizedAccessException)
            {
                log.Failure(DesktopEvent.InstanceFailed, ex);
            }
            return;
        }

        log.Cleanup();
        log.Write(options.Background ? DesktopEvent.BackgroundStarted : DesktopEvent.Started);
        using var form = new MainForm(options, paths, log);
        _ = form.Handle;
        instance.Listen(() =>
        {
            try { form.BeginInvoke(form.ShowFromTray); }
            catch (InvalidOperationException) when (!form.IsHandleCreated) { }
        });
        if (!options.Background) form.Show();
        form.BeginInvoke(form.InitializeBrowser);
        // Application.Run automatically shows a context's MainForm, even for --background.
        using var context = new ApplicationContext();
        form.FormClosed += (_, _) => context.ExitThread();
        Application.Run(context);
        log.Write(DesktopEvent.Exit);
    }
}
