namespace LiPictureCloud.Desktop;

internal sealed class TrayController : IDisposable
{
    private readonly ContextMenuStrip menu = new();
    private readonly NotifyIcon tray;

    public TrayController(Icon icon, Action open, Action exit)
    {
        menu.Items.Add("打开", null, (_, _) => open());
        menu.Items.Add("找截图", null, (_, _) => open());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出", null, (_, _) => exit());
        tray = new NotifyIcon
        {
            Icon = icon, Text = "LiPictureCloud", ContextMenuStrip = menu, Visible = true
        };
        tray.DoubleClick += (_, _) => open();
    }

    public void Dispose()
    {
        tray.Dispose();
        menu.Dispose();
    }
}
