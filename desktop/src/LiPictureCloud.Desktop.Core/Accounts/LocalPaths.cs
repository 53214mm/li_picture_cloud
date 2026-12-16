using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed class LocalPaths(SiteKey site)
{
    public string Root { get; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "LiPictureCloud", site.ToString().ToLowerInvariant());

    public string WebView2 => Path.Combine(Root, "WebView2");
    public string Logs => Path.Combine(Root, "logs");
    public string Window => Path.Combine(Root, "window.json");
}
