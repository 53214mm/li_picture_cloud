using System.Net;

namespace LiPictureCloud.Desktop.Core.Api;

public sealed class PlatformApiException(HttpStatusCode statusCode, string code) : Exception(code)
{
    public HttpStatusCode StatusCode => statusCode;
    public string Code { get; } = code;
}
