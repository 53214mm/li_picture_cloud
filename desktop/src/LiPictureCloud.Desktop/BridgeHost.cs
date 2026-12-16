using System.Text.Json;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Config;
using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Shell;
using Microsoft.Web.WebView2.Core;

namespace LiPictureCloud.Desktop;

internal sealed class BridgeHost
{
    private readonly CoreWebView2 web;
    private readonly NavigationPolicy policy;
    private readonly DesktopLog log;
    private readonly BridgeDispatcher dispatcher;
    private ulong navigationId;

    internal BridgeHost(CoreWebView2 web, NavigationPolicy policy, DesktopOptions options, DesktopLog log)
    {
        this.web = web;
        this.policy = policy;
        this.log = log;
        dispatcher = new BridgeDispatcher(policy, log);
        dispatcher.Register("hello", _ => Task.FromResult<object?>(new
        {
            version = Application.ProductVersion.Split('+')[0],
            site = options.Site.ToString().ToLowerInvariant(),
            deviceId = (string?)null,
            boundUserId = (string?)null,
            deviceName = (string?)null,
            source = (object?)null
        }));
        web.NavigationStarting += (_, e) => navigationId = e.NavigationId;
        web.WebMessageReceived += Receive;
        web.FrameCreated += ObserveFrame;
    }

    private void ObserveFrame(object? sender, CoreWebView2FrameCreatedEventArgs e)
    {
        // Frame messages have their own WebView2 event. Only the main document owns the bridge.
        e.Frame.WebMessageReceived += (_, _) => log.Write(DesktopEvent.MessageRejected);
        e.Frame.FrameCreated += ObserveFrame;
    }

    private async void Receive(object? sender, CoreWebView2WebMessageReceivedEventArgs e)
    {
        try
        {
            ulong document = navigationId;
            string? reply = await dispatcher.HandleAsync(e.Source, e.WebMessageAsJson);
            if (reply != null && document == navigationId && policy.IsSiteOrigin(web.Source))
                web.PostWebMessageAsString(reply);
        }
        catch (Exception ex) { log.Failure(DesktopEvent.BridgeFailed, ex); }
    }

    internal void Push(string type, object? payload)
    {
        if (policy.IsSiteOrigin(web.Source))
            web.PostWebMessageAsString(JsonSerializer.Serialize(new { type, payload }, JsonSerializerOptions.Web));
    }

#if DEBUG
    internal async Task ShowPanelAsync()
    {
        if (!policy.IsSiteOrigin(web.Source)) return;
        using var stream = typeof(BridgeHost).Assembly.GetManifestResourceStream("bridge-panel.js")!;
        using var reader = new StreamReader(stream);
        await web.ExecuteScriptAsync(reader.ReadToEnd());
    }
#endif
}
