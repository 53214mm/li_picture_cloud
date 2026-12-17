namespace LiPictureCloud.Desktop.Core.Shell;

public enum NavigationDecision { Allow, OpenExternal, Block }

public sealed class NavigationPolicy(string siteOrigin)
{
    public bool IsSiteOrigin(string source) =>
        Uri.TryCreate(source, UriKind.Absolute, out var uri) &&
        uri.Scheme is "http" or "https" &&
        uri.GetLeftPart(UriPartial.Authority).Equals(siteOrigin, StringComparison.OrdinalIgnoreCase);

    public NavigationDecision TopLevel(string url)
    {
        if (Preview.PreviewRequest.Reserved(url)) return NavigationDecision.Block;
        if (url == "about:blank" || IsSiteOrigin(url)) return NavigationDecision.Allow;
        return Uri.TryCreate(url, UriKind.Absolute, out var uri) && uri.Scheme is "http" or "https"
            ? NavigationDecision.OpenExternal
            : NavigationDecision.Block;
    }

    public NavigationDecision Frame(string url) => TopLevel(url) == NavigationDecision.Allow
        ? NavigationDecision.Allow : NavigationDecision.Block;
}
