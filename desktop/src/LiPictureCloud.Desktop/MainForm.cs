using System.Diagnostics;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Config;
using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Ingest;
using LiPictureCloud.Desktop.Core.Recall;
using LiPictureCloud.Desktop.Core.Shell;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace LiPictureCloud.Desktop;

internal sealed class MainForm : Form
{
    private readonly WebView2 browser = new() { Dock = DockStyle.Fill };
    private readonly DesktopOptions options;
    private readonly LocalPaths paths;
    private readonly DesktopLog log;
    private readonly NavigationPolicy navigation;
    private readonly TrayController tray;
    private readonly Icon windowIcon;
    private readonly Icon trayIcon;
    private readonly PendingSignal recall = new();
    private BridgeHost? bridge;
    private PreviewHost? preview;
    private readonly System.Windows.Forms.Timer probeTimer = new() { Interval = 60_000 };
    private readonly System.Windows.Forms.Timer statusTimer = new() { Interval = 1000 };
    private readonly CancellationTokenSource lifetime = new();
    private PlatformClient? client;
    private SourceSession? sources;
    private readonly Autostart autostart;
    private bool exiting;
    private bool everShown;

    public MainForm(DesktopOptions options, LocalPaths paths, DesktopLog log)
    {
        this.options = options;
        this.paths = paths;
        this.log = log;
        navigation = new NavigationPolicy(options.SiteOrigin);
        Text = "LiPictureCloud";
        using var ico = typeof(MainForm).Assembly.GetManifestResourceStream("app.ico")!;
        windowIcon = new Icon(ico);
        Icon = windowIcon;
        ico.Position = 0;
        trayIcon = IconPicker.Load(ico, SystemInformation.SmallIconSize);
        MinimumSize = new Size(640, 480);
        StartPosition = FormStartPosition.CenterScreen;
        Size = new Size(1200, 800);
        RestoreBoundsIfVisible();
        Controls.Add(browser);
        autostart = new Autostart(new RegistryRunKey(), Application.ExecutablePath, options.Site,
            Program.IsDebugBuild);
        tray = new TrayController(trayIcon, ShowFromTray, FocusRecall, Exit, autostart, log);
#if DEBUG
        tray.AddPanel(async () =>
        {
            ShowFromTray();
            if (bridge == null) return;
            try { await bridge.ShowPanelAsync(); }
            catch (Exception ex) { log.Failure(DesktopEvent.BridgeFailed, ex); }
        });
#endif
    }

    internal async void InitializeBrowser()
    {
        try
        {
            int attempt = 1;
            await RetryPolicy.RunAsync(async () =>
            {
                if (IsDisposed || exiting) return;
                var env = await CoreWebView2Environment.CreateAsync(userDataFolder: paths.WebView2);
                if (!IsDisposed && !exiting) await browser.EnsureCoreWebView2Async(env);
            }, WebViewStartup.IsDataFolderBusy, WebViewStartup.Delays, delay =>
            {
                log.WebViewRetry(++attempt);
                return Task.Delay(delay, lifetime.Token);
            });
            if (IsDisposed || exiting) return;
            var web = browser.CoreWebView2;
            web.NavigationStarting += (_, e) => e.Cancel = !AllowNavigation(e.Uri);
            web.FrameNavigationStarting += (_, e) =>
            {
                e.Cancel = navigation.Frame(e.Uri) != NavigationDecision.Allow;
                if (e.Cancel) log.Write(DesktopEvent.NavigationBlocked);
            };
            web.NewWindowRequested += (_, e) =>
            {
                e.Handled = true;
                if (AllowNavigation(e.Uri)) web.Navigate(e.Uri);
            };
            // A custom Debug URL must never share dev account state or receive device details.
            bool knownSite = options.Site != SiteKey.Dev || options.SiteOrigin == "http://localhost:5174";
            AccountCoordinator? accounts = null;
            SessionProbe? probe = null;
            PairingFlow? flow = null;
            SourceHandlers? folders = null;
            SourceControls? controls = null;
            RecallGateway? gateway = null;
            if (knownSite)
            {
                client = new PlatformClient(options.SiteOrigin);
                accounts = new AccountCoordinator(paths);
                flow = new PairingFlow(accounts, client);
                sources = new SourceSession(paths, accounts, client, new ImagePreparer());
                controls = new(accounts, client, () => sources.Current, sources);
                tray.AttachSource(controls, lifetime.Token, log);
                folders = new(paths, accounts, client, PickFolder, enabled =>
                {
                    if (enabled) autostart.Enable();
                    else autostart.Disable();
                }, sources.Restart);
                async Task<string> ReadCookies(string url)
                {
                    var cookies = await web.CookieManager.GetCookiesAsync(url);
                    return string.Join("; ", cookies.Select(c => $"{c.Name}={c.Value}"));
                }
                probe = new SessionProbe(client, () => ReadCookies(options.SiteOrigin + "/api/user/current"), log);
                gateway = new RecallGateway(accounts, client, ReadCookies, log);
                using var stream = typeof(MainForm).Assembly.GetManifestResourceStream("session-hook.js")!;
                using var reader = new StreamReader(stream);
                await web.AddScriptToExecuteOnDocumentCreatedAsync(reader.ReadToEnd()
                    .Replace("__LP_ORIGIN__", JsonSerializer.Serialize(options.SiteOrigin)));
                if (IsDisposed || exiting) return;
            }
            preview = new PreviewHost(web,options.SiteOrigin,accounts,sources,paths);
            bridge = new BridgeHost(web, navigation, options, log, accounts, probe, flow, folders, controls,
                lifetime.Token, recall, () => browser.Focus(), gateway);
            if (sources != null)
            {
                sources.Changed += bridge.MarkChanged;
                var ui = SynchronizationContext.Current!;
                var activePreview = sources.Current?.Preview;
                sources.Changed += () =>
                {
                    if (sources.Current?.Preview == activePreview) return;
                    ui.Post(_ =>
                    {
                        if (exiting || IsDisposed || sources.Current?.Preview == activePreview) return;
                        if (activePreview != null) bridge.Push("previewsInvalidated",null);
                        activePreview = sources.Current?.Preview;
                    },null);
                };
                sources.DeviceRevoked += () =>
                {
                    if (exiting || IsDisposed) return;
                    tray.Alert("这台电脑已在别处移除");
                    bridge.Push("deviceRevoked", null);
                };
                bool warned = false;
                bool unavailable = false;
                statusTimer.Tick += (_, _) =>
                {
                    bridge.PublishStatus();
                    bool held = sources.Current?.MassMissing == true;
                    if (held && !warned) tray.Alert("文件夹里大量图片不见了，暂不同步删除");
                    warned = held;
                    bool offline = sources.Current?.Status == "UNAVAILABLE";
                    if (offline && !unavailable) tray.Alert("来源暂不可用");
                    unavailable = offline;
                };
                statusTimer.Start();
            }
            web.NavigationCompleted += async (_, e) =>
            {
                if (!e.IsSuccess && e.WebErrorStatus != CoreWebView2WebErrorStatus.OperationCanceled)
                    log.Write(DesktopEvent.NavigationFailed, "status", e.WebErrorStatus.ToString());
                await bridge.RefreshAsync();
            };
            Activated += async (_, _) => await bridge.RefreshAsync();
            probeTimer.Tick += async (_, _) => await bridge.RefreshAsync();
            probeTimer.Start();
            web.Navigate(options.StartUrl);
        }
        catch (Exception ex)
        {
            if (IsDisposed || exiting) return;
            log.Failure(DesktopEvent.StartFailed, ex);
            if (Visible) MessageBox.Show(this, "无法启动内置浏览器，请检查 WebView2 运行时。", Text);
            Exit();
        }
    }

    private string? PickFolder()
    {
        using var dialog = new FolderBrowserDialog
        {
            Description = "选择要自动整理的图片文件夹", UseDescriptionForTitle = true,
            ShowNewFolderButton = false
        };
        return dialog.ShowDialog(this) == DialogResult.OK ? dialog.SelectedPath : null;
    }

    private bool AllowNavigation(string url)
    {
        switch (navigation.TopLevel(url))
        {
            case NavigationDecision.Allow:
                return true;
            case NavigationDecision.OpenExternal:
                try
                {
                    using var process = Process.Start(new ProcessStartInfo(new Uri(url).AbsoluteUri)
                        { UseShellExecute = true });
                    log.Write(DesktopEvent.ExternalOpened);
                }
                catch (Exception ex) { log.Failure(DesktopEvent.ExternalFailed, ex); }
                break;
            default:
                log.Write(DesktopEvent.NavigationBlocked);
                break;
        }
        return false;
    }

    internal void ShowFromTray()
    {
        if (exiting || IsDisposed) return;
        Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
        log.Write(DesktopEvent.Activated);
    }

    internal void FocusRecall()
    {
        if (exiting || IsDisposed) return;
        ShowFromTray();
        browser.Focus();
        if (recall.Request()) bridge?.PushFocusRecall();
    }

    private void Exit()
    {
        exiting = true;
        Close();
    }

    protected override void OnShown(EventArgs e)
    {
        everShown = true;
        base.OnShown(e);
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        base.OnFormClosing(e);
        if (e.Cancel) return;
        if (everShown) SaveBounds();
        if (!exiting && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
            log.Write(DesktopEvent.Hidden);
        }
    }

    private void RestoreBoundsIfVisible()
    {
        try
        {
            if (!File.Exists(paths.Window)) return;
            var rect = JsonSerializer.Deserialize<Rectangle>(File.ReadAllText(paths.Window));
            if (rect.Width < MinimumSize.Width || rect.Height < MinimumSize.Height) return;
            var screen = Screen.FromRectangle(rect).WorkingArea;
            if (!screen.IntersectsWith(rect)) return;
            rect.Width = Math.Min(rect.Width, screen.Width);
            rect.Height = Math.Min(rect.Height, screen.Height);
            rect.X = Math.Clamp(rect.X, screen.Left, screen.Right - rect.Width);
            rect.Y = Math.Clamp(rect.Y, screen.Top, screen.Bottom - rect.Height);
            StartPosition = FormStartPosition.Manual;
            Bounds = rect;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
        {
            log.Failure(DesktopEvent.WindowStateFailed, ex);
        }
    }

    private void SaveBounds()
    {
        try
        {
            Directory.CreateDirectory(paths.Root);
            var bounds = WindowState == FormWindowState.Normal ? Bounds : RestoreBounds;
            File.WriteAllText(paths.Window, JsonSerializer.Serialize(bounds));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            log.Failure(DesktopEvent.WindowStateFailed, ex);
        }
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            recall.Close();
            probeTimer.Dispose();
            statusTimer.Dispose();
            if (!lifetime.IsCancellationRequested) lifetime.Cancel();
            lifetime.Dispose();
            preview?.Dispose();
            sources?.Dispose();
            client?.Dispose();
            tray?.Dispose();
            trayIcon?.Dispose();
            windowIcon?.Dispose();
        }
        base.Dispose(disposing);
    }
}
