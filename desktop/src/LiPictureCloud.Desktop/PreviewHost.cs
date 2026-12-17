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
    private readonly PendingCompletions<CoreWebView2WebResourceRequestedEventArgs> pending = new();

    internal PreviewHost(CoreWebView2 web,string site,AccountCoordinator? accounts,SourceSession? session,LocalPaths paths)
    {
        this.web = web;
        document = new(site);
        if (accounts != null && session != null)
            channel = new(document,accounts,()=>session.Current?.Preview,paths,new ThumbnailMaker());
        // Match all schemes and ports. Reserved checks the actual host, ignoring matches in query strings.
        web.AddWebResourceRequestedFilter("*device.lipicturecloud.local*",CoreWebView2WebResourceContext.All,CoreWebView2WebResourceRequestSourceKinds.All);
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
        if (channel == null) return;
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
            // WebView2's Dispose already calls Complete. Acquire only while accepting work.
            await pending.RunAsync(e, () => e.GetDeferral().Dispose, token => channel.HandleAsync(input,r =>
            {
                if (!token.IsCancellationRequested && r.Status == 200) e.Response = Response(r);
            },token));
        }
        catch (Exception) { /* Keep the empty response if the renderer is shutting down. */ }
    }

    private CoreWebView2WebResourceResponse Response(ChannelResponse r) =>
        web.Environment.CreateWebResourceResponse(new MemoryStream(r.Body ?? [],false),
            r.Status,r.Status == 200 ? "OK" : "Not Found",r.Headers(document.Site));

    // Keep returning the default empty 404 until the owning WebView itself closes.
    public void Dispose() => pending.Dispose();
}
