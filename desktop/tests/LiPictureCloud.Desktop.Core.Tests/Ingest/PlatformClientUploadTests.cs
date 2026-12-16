using System.Net;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

public class PlatformClientUploadTests
{
    private sealed class Handler(Func<HttpRequestMessage, Task<HttpResponseMessage>> send) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) => send(request);
    }

    [Fact] public async Task BodyHasBase64AndContentLength()
    {
        var image = new PreparedImage([255,216,0], 30, 40, "文字");
        using var client = new PlatformClient("https://example.test", new Handler(async request =>
        {
            Assert.Equal("/api/device/assets", request.RequestUri!.AbsolutePath);
            Assert.Equal("Device", request.Headers.Authorization!.Scheme);
            Assert.False(request.Headers.Contains("Cookie"));
            Assert.Equal("application/json", request.Content!.Headers.ContentType!.MediaType);
            var length = request.Content.Headers.ContentLength;
            var bytes = await request.Content.ReadAsByteArrayAsync();
            Assert.Equal(bytes.Length, length);
            using var body = JsonDocument.Parse(bytes);
            Assert.Equal(image.Jpeg, body.RootElement.GetProperty("image").GetBytesFromBase64());
            Assert.Equal("文字", body.RootElement.GetProperty("ocrText").GetString());
            Assert.Equal(DateTimeKind.Utc, body.RootElement.GetProperty("capturedAt").GetDateTime().Kind);
            return new(HttpStatusCode.OK) { Content = new StringContent("""{"code":0,"data":{"assetId":9,"status":"READY"}}""") };
        }));
        Assert.Equal(9, await client.UploadAssetAsync("test", new("hash","uploading",0,null,0,1,"a.jpg",null), image, default));
    }

    [Fact] public async Task RetryAfterIsParsed()
    {
        using var client = new PlatformClient("https://example.test", new Handler(_ =>
        {
            var reply = new HttpResponseMessage(HttpStatusCode.TooManyRequests)
                { Content = new StringContent("""{"code":42900,"message":"BUSY"}""") };
            reply.Headers.Add("Retry-After","5");
            return Task.FromResult(reply);
        }));
        var ex = await Assert.ThrowsAsync<PlatformApiException>(() => client.LookupAsync("test", ["h"], default));
        Assert.Equal(5, ex.RetryAfter);
        Assert.Equal("BUSY", ex.Code);
    }
}
