using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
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
    private readonly AccountCoordinator? accounts;
    private readonly SessionProbe? probe;
    private readonly CancellationToken lifetime;

    internal BridgeHost(CoreWebView2 web, NavigationPolicy policy, DesktopOptions options, DesktopLog log,
        AccountCoordinator? accounts, SessionProbe? probe, PairingFlow? flow, CancellationToken lifetime)
    {
        this.web = web;
        this.policy = policy;
        this.log = log;
        this.accounts = accounts;
        this.probe = probe;
        this.lifetime = lifetime;
        dispatcher = new BridgeDispatcher(policy, log);
        dispatcher.Register("hello", _ => Task.FromResult<object?>(new
        {
            version = Application.ProductVersion.Split('+')[0],
            site = options.Site.ToString().ToLowerInvariant(),
            deviceId = accounts?.Credential?.DeviceId.ToString(),
            boundUserId = accounts?.Credential?.BoundUserId.ToString(),
            deviceName = accounts?.Credential == null ? null : Environment.MachineName,
            source = (object?)null
        }));
        dispatcher.Register("sessionChanged", async payload =>
        {
            string? reason = payload.ValueKind == JsonValueKind.Object &&
                payload.TryGetProperty("reason", out var value) && value.ValueKind == JsonValueKind.String
                ? value.GetString() : null;
            var checking = RefreshAsync(reason ?? "unknown");
            Push("sessionChanged", null);
            await checking;
            return null;
        });
        if (flow != null) dispatcher.Register("pair", async payload =>
        {
            PairingStart start;
            try { start = await flow.StartAsync(lifetime); }
            catch (PlatformApiException ex) { throw new BridgeError(ex.Code); }
            if (start.DeviceId is long existing)
                return new { deviceId = existing.ToString(), start.DeviceName, alreadyPaired = true };
            _ = ObservePairingAsync(start.Completion, navigationId);
            return new { start.UserCode, start.DeviceName };
        });
        web.NavigationStarting += (_, e) => { if (!e.Cancel) navigationId = e.NavigationId; };
        web.WebMessageReceived += Receive;
        web.FrameCreated += ObserveFrame;
    }

    internal async Task RefreshAsync(string? change = null)
    {
        if (accounts == null || probe == null || lifetime.IsCancellationRequested) return;
        try { await accounts.RefreshAsync(probe.ProbeAsync, change); }
        catch (Exception ex) { log.Failure(DesktopEvent.AccountStateFailed, ex); }
    }

    private async Task ObservePairingAsync(Task<long> completion, ulong document)
    {
        try
        {
            long id = await completion;
            log.Write(DesktopEvent.Paired);
            if (!lifetime.IsCancellationRequested && document == navigationId && accounts?.Credential?.DeviceId == id)
                Push("paired", new { deviceId = id.ToString() });
        }
        catch (Exception ex)
        {
            if (lifetime.IsCancellationRequested) return;
            log.Failure(DesktopEvent.PairFailed, ex);
            if (document == navigationId)
                Push("pairFailed", new { error = ex is BridgeError e ? e.Code : "PAIRING_FAILED" });
        }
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
