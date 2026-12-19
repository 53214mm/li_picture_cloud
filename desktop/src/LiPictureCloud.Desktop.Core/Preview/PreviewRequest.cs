using System.Globalization;
using System.Text.RegularExpressions;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop.Core.Preview;

public sealed record PreviewRequest(string Method, string Url, string Origin, bool AnonymousImageOrFetch)
{
    public static bool Reserved(string url) => Uri.TryCreate(url,UriKind.Absolute,out var uri)
        && uri.IdnHost.TrimEnd('.').Equals("device.lipicturecloud.local",StringComparison.OrdinalIgnoreCase);

    public bool TryParse(string site,out bool thumb,out long id)
    {
        id = 0;
        thumb = false;
        if (Method != "GET" || Origin != site || !AnonymousImageOrFetch || Url.Length > 100) return false;
        var match = Regex.Match(Url,@"\A(?i:https://device\.lipicturecloud\.local)(?::443)?/(thumb|original)/([1-9][0-9]{0,18})\z");
        thumb = match.Groups[1].Value == "thumb";
        return match.Success && long.TryParse(match.Groups[2].Value,NumberStyles.None,CultureInfo.InvariantCulture,out id);
    }
}

public sealed class PreviewDocument(string site)
{
    private readonly NavigationPolicy policy = new(site);
    private ulong navigation;
    public string Site => site;
    public object? Stamp { get; private set; }
    public void Start(ulong id) { navigation = id; Stamp = null; }
    public void Complete(ulong id,bool success,string url)
    {
        if (id == navigation) Stamp = success && policy.IsSiteOrigin(url) ? new object() : null;
    }
}

public sealed record ChannelResponse(int Status,string? ContentType,byte[]? Body)
{
    public static readonly ChannelResponse Missing = new(404,null,null);
    public string Headers(string origin) =>
        $"Access-Control-Allow-Origin: {origin}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n" +
        (ContentType == null ? "" : $"Content-Type: {ContentType}\r\n");
}
