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

namespace LiPictureCloud.Desktop;

internal sealed class BridgeHost
{
    private readonly CoreWebView2 web;
    private readonly NavigationPolicy policy;
    private readonly DesktopLog log;
    private readonly Action focusBrowser;
    private readonly BridgeDispatcher dispatcher;
    private readonly IdentityNotice identity = new();
    private ulong navigationId;
    private readonly AccountCoordinator? accounts;
    private readonly SessionProbe? probe;
    private readonly CancellationToken lifetime;
    private readonly SourceControls? controls;
    private int dirty = 1;
    private SourceSnapshot? previous;
    private long lastPush;

    internal BridgeHost(CoreWebView2 web, NavigationPolicy policy, DesktopOptions options, DesktopLog log,
        AccountCoordinator? accounts, SessionProbe? probe, PairingFlow? flow, SourceHandlers? folders,
        SourceControls? controls, CancellationToken lifetime, PendingSignal recall, Action focusBrowser,
        RecallGateway? gateway = null)
    {
        this.focusBrowser = focusBrowser;
        this.web = web;
        this.policy = policy;
        this.log = log;
        this.accounts = accounts;
        this.probe = probe;
        this.lifetime = lifetime;
        this.controls = controls;
        dispatcher = new BridgeDispatcher(policy, log);
        dispatcher.RegisterRequest("hello", _ =>
        {
            long? user = accounts?.VerifiedUserId;
            var device = accounts?.Credential;
            return Task.FromResult<object?>(new
            {
                version = Application.ProductVersion.Split('+')[0],
                site = options.Site.ToString().ToLowerInvariant(),
                deviceId = device?.DeviceId.ToString(),
                boundUserId = device?.BoundUserId.ToString(),
                deviceName = device == null ? null : Environment.MachineName,
                source = controls?.Status() is { SourceStatus: not null } state ? state : null,
                session = new { verified = user.HasValue, userId = user?.ToString() }
            });
        });
        dispatcher.Register("sessionChanged", async payload =>
        {
            string? reason = payload.ValueKind == JsonValueKind.Object &&
                payload.TryGetProperty("reason", out var value) && value.ValueKind == JsonValueKind.String
                ? value.GetString() : null;
            await RefreshAsync(reason ?? "unknown");
            return null;
        });
        if (gateway != null)
        {
            gateway.SessionInvalid += () => _ = RefreshAsync("unauthorized");
            void Allow(string type, RecallOp op) => dispatcher.RegisterRequest(type, payload =>
                gateway.InvokeAsync(RecallCall.Parse(op, payload), () => navigationId, lifetime));
            Allow("recallCreate", RecallOp.Create);
            Allow("recallGet", RecallOp.Get);
            Allow("keepPut", RecallOp.KeepPut);
            Allow("keepPatch", RecallOp.KeepPatch);
            Allow("keepDelete", RecallOp.KeepDelete);
        }
        if (flow != null) dispatcher.RegisterRequest("pair", async payload =>
        {
            PairingStart start;
            try { start = await flow.StartAsync(lifetime); }
            catch (PlatformApiException ex) { throw new BridgeError(ex.Code); }
            if (start.DeviceId is long existing)
                return new { deviceId = existing.ToString(), start.DeviceName, alreadyPaired = true };
            _ = ObservePairingAsync(start.Completion, navigationId);
            return new { start.UserCode, start.DeviceName };
        });
        if (folders != null)
        {
            dispatcher.RegisterRequest("pickFolder", async _ =>
            {
                ulong document = navigationId;
                var choice = await folders.PickAsync(lifetime);
                if (document != navigationId) folders.ClearSelection();
                return choice == null ? new { cancelled = true } : choice;
            });
            dispatcher.RegisterRequest("enableSource", async payload =>
            {
                if (payload.ValueKind != JsonValueKind.Object ||
                    !payload.TryGetProperty("path", out var path) || path.ValueKind != JsonValueKind.String ||
                    !payload.TryGetProperty("autostart", out var auto) || auto.ValueKind is not (JsonValueKind.True or JsonValueKind.False))
                    throw new BridgeError("BAD_MESSAGE");
                var id = await folders.EnableAsync(path.GetString()!, auto.GetBoolean(), lifetime);
                return new { sourceId = id.ToString() };
            });
        }
        if (controls != null)
        {
            if (gateway != null) gateway.DeviceCheckRequested += controls.RequestVerify;
            dispatcher.RegisterRequest("recheck", payload =>
            {
                RequireNoArguments(payload);
                controls.RequestVerify();
                return Task.FromResult<object?>(new { });
            });
            dispatcher.RegisterRequest("removeSource", async _ =>
            {
                await controls.RemoveSourceAsync(lifetime);
                Push("previewsInvalidated",null);
                MarkChanged();
                return new { };
            });
            dispatcher.RegisterRequest("status", _ => Task.FromResult<object?>(controls.Status()));
            dispatcher.RegisterRequest("listFailures", payload =>
            {
                RequireNoArguments(payload);
                return Task.FromResult<object?>(controls.ListFailures());
            });
            dispatcher.RegisterRequest("retryFailed", _ => Task.FromResult<object?>(new { count = controls.RetryFailed() }));
            foreach (var action in new[] { "pause", "resume" })
                dispatcher.RegisterRequest(action, async _ =>
                {
                    await controls.SetPausedAsync(action == "pause", lifetime);
                    return new { };
                });
        }
        void Invite()
        {
            if (recall.Challenge != null && !lifetime.IsCancellationRequested)
                Push("recallChallenge",new { challenge = recall.Challenge });
        }
        dispatcher.Register("recallSubscribe", _ =>
        {
            Invite();
            return Task.FromResult<object?>(null);
        });
        dispatcher.Register("recallReady", payload =>
        {
            if (recall.Listen(payload.GetProperty("challenge").GetString())) PushFocusRecall();
            return Task.FromResult<object?>(null);
        });
        dispatcher.Register("recallUnsubscribe", payload =>
        {
            recall.Unlisten(payload.GetProperty("challenge").GetString());
            return Task.FromResult<object?>(null);
        });
        web.NavigationCompleted += (_,e) =>
        {
            if (lifetime.IsCancellationRequested || navigationId != e.NavigationId) return;
            recall.Complete(e.NavigationId,e.IsSuccess && policy.IsSiteOrigin(web.Source));
            Invite();
        };
        web.NavigationStarting += (_, e) =>
        {
            if (e.Cancel) return;
            recall.Start(e.NavigationId,policy.IsSiteOrigin(e.Uri));
            navigationId = e.NavigationId;
            previous = null;
            MarkChanged();
            folders?.ClearSelection();
        };
        web.WebMessageReceived += Receive;
        web.FrameCreated += ObserveFrame;
    }

    private static void RequireNoArguments(JsonElement payload)
    {
        if (payload.ValueKind == JsonValueKind.Undefined) return;
        if (payload.ValueKind != JsonValueKind.Object || payload.EnumerateObject().Any())
            throw new BridgeError("BAD_MESSAGE");
    }

    internal async Task RefreshAsync(string? change = null)
    {
        if (accounts == null || probe == null || lifetime.IsCancellationRequested) return;
        var before = accounts.Credential;
        try
        {
            await accounts.RefreshAsync(() =>
            {
                // The coordinator has locked the old account. Notify before even a synchronous probe.
                if (change != null) Push("sessionChanged", null);
                return probe.ProbeAsync();
            }, change);
            if (before != null && change == null && !lifetime.IsCancellationRequested &&
                (!ReferenceEquals(before,accounts.Credential) || !accounts.PreviewAllowedFor(before.BoundUserId)))
                Push("previewsInvalidated",null);
        }
        catch (Exception ex) { log.Failure(DesktopEvent.AccountStateFailed, ex); }
        finally
        {
            MarkChanged();
            if (!lifetime.IsCancellationRequested &&
                identity.ShouldPush(accounts.VerifiedUserId, accounts.Credential?.DeviceId, change != null))
            {
                try { Push("identityChanged", null); }
                catch (Exception ex) { log.Failure(DesktopEvent.BridgeFailed, ex); }
            }
        }
    }

    internal void MarkChanged() => Interlocked.Exchange(ref dirty, 1);

    internal void PublishStatus()
    {
        if (controls == null || lifetime.IsCancellationRequested || Environment.TickCount64 - lastPush < 1000) return;
        if (Interlocked.Exchange(ref dirty, 0) == 0 && previous?.QuotaPausedUntil == null) return;
        try
        {
            var state = controls.Status();
            if (state == previous || !policy.IsSiteOrigin(web.Source)) return;
            if (previous?.SourceStatus != null && (state.SourceStatus == null || state.Ready < previous.Ready))
                Push("previewsInvalidated",null);
            Push("statusChanged", state);
            previous = state;
            lastPush = Environment.TickCount64;
        }
        catch (Exception ex) { log.Failure(DesktopEvent.BridgeFailed, ex); }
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
            if (reply != null && !lifetime.IsCancellationRequested && document == navigationId && policy.IsSiteOrigin(web.Source))
                web.PostWebMessageAsString(reply);
        }
        catch (Exception ex) { log.Failure(DesktopEvent.BridgeFailed, ex); }
    }

    internal void PushFocusRecall()
    {
        if (lifetime.IsCancellationRequested || !policy.IsSiteOrigin(web.Source)) return;
        focusBrowser();
        Push("focusRecall",null);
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
