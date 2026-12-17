using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Ingest;
using LiPictureCloud.Desktop.Core.Preview;
using Microsoft.Web.WebView2.Core;

namespace LiPictureCloud.Desktop;

internal sealed class PreviewHost : IDisposable
{
    private readonly CoreWebView2 web;
    private readonly PreviewDocument document;
    private readonly LocalImageChannel? channel;
    private readonly CancellationTokenSource lifetime = new();
    private readonly Dictionary<CoreWebView2WebResourceRequestedEventArgs,CoreWebView2Deferral> pending = [];

    internal PreviewHost(CoreWebView2 web,string site,AccountCoordinator? accounts,SourceSession? session,LocalPaths paths)
    {
        this.web = web;
        document = new(site);
        if (accounts != null && session != null)
            channel = new(document,accounts,()=>session.Current?.Preview,paths,new ThumbnailMaker());
        // Cover every scheme, port, source kind and credential form. Filter on parsed host before taking a deferral.
        web.AddWebResourceRequestedFilter("*",CoreWebView2WebResourceContext.All,CoreWebView2WebResourceRequestSourceKinds.All);
        web.WebResourceRequested += Requested;
        web.NavigationStarting += (_,e) => document.Start(e.NavigationId);
        web.NavigationCompleted += (_,e) => document.Complete(e.NavigationId,e.IsSuccess,web.Source);
    }

    private async void Requested(object? sender,CoreWebView2WebResourceRequestedEventArgs e)
    {
        var request = e.Request;
        if (!PreviewRequest.Reserved(request.Uri)) return;
        // Default-deny synchronously, including errors while reading the request or acquiring a deferral.
        e.Response = Response(ChannelResponse.Missing);
        if (channel == null || lifetime.IsCancellationRequested) return;
        try
        {
            var headers = request.Headers;
            bool anonymous = e.RequestedSourceKind == CoreWebView2WebResourceRequestSourceKinds.Document
                && e.ResourceContext is CoreWebView2WebResourceContext.Image or CoreWebView2WebResourceContext.Fetch
                    or CoreWebView2WebResourceContext.XmlHttpRequest
                && headers.Contains("Origin") && !headers.Contains("Cookie") && !headers.Contains("Authorization")
                && (!headers.Contains("Sec-Fetch-Mode") || headers.GetHeader("Sec-Fetch-Mode") == "cors");
            if (!anonymous) return;
            var input = new PreviewRequest(request.Method,request.Uri,headers.GetHeader("Origin"),true);
            pending.Add(e,e.GetDeferral());
            await channel.HandleAsync(input,r =>
            {
                if (pending.ContainsKey(e) && r.Status == 200) e.Response = Response(r);
            },lifetime.Token);
        }
        catch (Exception) { /* Keep the empty response if the renderer is shutting down. */ }
        finally { Complete(e); }
    }

    private CoreWebView2WebResourceResponse Response(ChannelResponse r) =>
        web.Environment.CreateWebResourceResponse(new MemoryStream(r.Body ?? [],false),
            r.Status,r.Status == 200 ? "OK" : "Not Found",r.Headers(document.Site));

    private void Complete(CoreWebView2WebResourceRequestedEventArgs request)
    {
        if (!pending.Remove(request,out var deferral)) return;
        // WebView2 completes the deferred request inside Dispose. Calling Complete too throws E_ILLEGAL_METHOD_CALL.
        try { deferral.Dispose(); }
        catch (Exception) when (lifetime.IsCancellationRequested) { }
    }

    public void Dispose()
    {
        // Closing a WinForms window and leaving the owning using block can both dispose it.
        if (lifetime.IsCancellationRequested) return;
        lifetime.Cancel();
        web.WebResourceRequested -= Requested;
        foreach (var request in pending.Keys.ToArray()) Complete(request);
        lifetime.Dispose();
    }
}
