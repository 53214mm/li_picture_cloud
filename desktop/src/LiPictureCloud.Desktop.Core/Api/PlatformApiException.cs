using System.Net;

namespace LiPictureCloud.Desktop.Core.Api;

public sealed class PlatformApiException(HttpStatusCode statusCode, string code, int? retryAfter = null) : Exception(code)
{
    public bool DeviceRejected => StatusCode == HttpStatusCode.Unauthorized &&
        Code is "DEVICE_REVOKED" or "DEVICE_UNAUTHORIZED";
    public int? RetryAfter { get; } = retryAfter;
    public HttpStatusCode StatusCode => statusCode;
    public string Code { get; } = code;
}
