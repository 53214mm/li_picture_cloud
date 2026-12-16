namespace LiPictureCloud.Desktop.Core.Config;

public enum SiteKey { Prod, Test, Dev }

public sealed record DesktopOptions(SiteKey Site, string StartUrl, bool Background)
{
    public string SiteOrigin => new Uri(StartUrl).GetLeftPart(UriPartial.Authority);

    public static DesktopOptions Parse(string[] args, bool isDebugBuild)
    {
        bool background = false;
        string? site = null, url = null;
        for (int i = 0; i < args.Length; i++)
        {
            switch (args[i])
            {
                case "--background" when !background:
                    background = true;
                    break;
                case "--site" when site == null && i + 1 < args.Length:
                    site = args[++i];
                    break;
                case "--url" when isDebugBuild && url == null && i + 1 < args.Length:
                    url = args[++i];
                    break;
                default:
                    throw new ArgumentException("启动参数无效。请检查站点和构建版本。");
            }
        }

        if (url != null)
        {
            if (site != null || !Uri.TryCreate(url, UriKind.Absolute, out var uri) ||
                uri.Scheme is not ("http" or "https") || uri.UserInfo.Length != 0)
                throw new ArgumentException("调试地址应为 HTTP 或 HTTPS，且不能同时指定站点。");
            return new(SiteKey.Dev, url, background);
        }

        return (site ?? (isDebugBuild ? "dev" : "prod")) switch
        {
            "prod" => new(SiteKey.Prod, "https://lipicturecloud.com", background),
            "test" => new(SiteKey.Test, "https://test.lipicturecloud.com", background),
            "dev" => new(SiteKey.Dev, "http://localhost:5174", background),
            _ => throw new ArgumentException("未知站点。")
        };
    }
}
