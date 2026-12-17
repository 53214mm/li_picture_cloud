using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed class LocalPaths(SiteKey site, string? baseDirectory = null)
{
    public string Root { get; } = Path.Combine(
        baseDirectory ?? Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "LiPictureCloud", site.ToString().ToLowerInvariant());

    public string WebView2 => Path.Combine(Root, "WebView2");
    public string Logs => Path.Combine(Root, "logs");
    public string Window => Path.Combine(Root, "window.json");
    public string ThumbFile(long userId, long assetId) =>
        Path.Combine(UserDir(userId), "thumbs", FormattableString.Invariant($"{assetId}.jpg"));

    public string UserDir(long userId)
    {
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(userId);
        return Path.Combine(Root, FormattableString.Invariant($"u{userId}"));
    }
}
