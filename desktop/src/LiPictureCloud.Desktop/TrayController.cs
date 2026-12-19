using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Ingest;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop;

internal sealed class TrayController : IDisposable
{
    private readonly ContextMenuStrip menu = new();
    private readonly NotifyIcon tray;

    public TrayController(Icon icon, Action open, Action find, Action exit, Autostart autostart, DesktopLog log)
    {
        menu.Items.Add("打开", null, (_, _) => open());
        menu.Items.Add("找截图", null, (_, _) => find());
        var startup = new ToolStripMenuItem("登录 Windows 后自动启动");
        menu.Items.Add(startup);
        menu.Opening += (_, _) => UpdateStartup(toggle: false);
        startup.Click += (_, _) => UpdateStartup(toggle: true);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出", null, (_, _) => exit());
        tray = new NotifyIcon
        {
            Icon = icon, Text = "LiPictureCloud", ContextMenuStrip = menu, Visible = true
        };
        tray.DoubleClick += (_, _) => open();

        void UpdateStartup(bool toggle)
        {
            try
            {
                if (toggle)
                {
                    if (startup.Checked) autostart.Disable();
                    else autostart.Enable();
                }
                startup.Checked = autostart.IsEnabled;
                startup.Enabled = true;
                if (toggle)
                    log.Write(startup.Checked ? DesktopEvent.AutostartEnabled : DesktopEvent.AutostartDisabled);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException)
            {
                log.Failure(DesktopEvent.AutostartFailed, ex);
                startup.Enabled = false;
                if (toggle) MessageBox.Show("无法更改登录启动设置，请检查当前账号的权限。", "LiPictureCloud");
            }
        }
    }

    internal void Alert(string message) =>
        tray.ShowBalloonTip(5000, "LiPictureCloud", message, ToolTipIcon.Warning);

    internal void AttachSource(SourceControls controls, CancellationToken lifetime, DesktopLog log)
    {
        var toggle = new ToolStripMenuItem("暂停自动整理") { Enabled = false };
        menu.Items.Insert(2, toggle);
        menu.Opening += (_, _) =>
        {
            toggle.Enabled = controls.CanToggle;
            toggle.Text = controls.Paused ? "继续自动整理" : "暂停自动整理";
        };
        toggle.Click += async (_, _) =>
        {
            try { await controls.SetPausedAsync(!controls.Paused, lifetime); }
            catch (Exception ex)
            {
                if (lifetime.IsCancellationRequested) return;
                log.Failure(DesktopEvent.HandlerFailed, ex);
                MessageBox.Show("更改自动整理状态失败，请稍后重试。", "LiPictureCloud");
            }
        };
    }

#if DEBUG
    public void AddPanel(Action show) =>
        menu.Items.Insert(menu.Items.Count - 2, new ToolStripMenuItem("桥接调试面板", null, (_, _) => show()));
#endif

    public void Dispose()
    {
        tray.Dispose();
        menu.Dispose();
    }
}
