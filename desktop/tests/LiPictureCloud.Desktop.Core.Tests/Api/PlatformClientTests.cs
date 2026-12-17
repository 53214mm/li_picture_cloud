using System.Net;
using System.Text;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Accounts;

namespace LiPictureCloud.Desktop.Core.Tests.Api;

public class PlatformClientTests
{
    private sealed class Stub(Func<HttpRequestMessage, HttpResponseMessage> respond) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
            => Task.FromResult(respond(request));
    }

    private static PlatformClient Fake(HttpStatusCode status, string json, Action<HttpRequestMessage>? check = null)
        => new("https://example.org", new Stub(request =>
        {
            check?.Invoke(request);
            return new HttpResponseMessage(status) { Content = new StringContent(json, Encoding.UTF8, "application/json") };
        }));

    [Fact]
    public async Task PollPendingMapsTo202()
    {
        using var api = Fake(HttpStatusCode.Accepted, """{"code":0,"data":{"status":"PENDING"}}""");
        Assert.True((await api.PollAsync("a", "fixture")).Pending);
    }

    [Fact]
    public async Task PollIssuedReturnsCredential()
    {
        using var api = Fake(HttpStatusCode.OK,
            """{"code":0,"data":{"deviceId":"9007199254740993","deviceToken":"fixture","boundUserId":7}}""",
            request => Assert.Equal("/api/device/pairings/a/token", request.RequestUri!.AbsolutePath));
        var issued = await api.PollAsync("a","fixture");
        Assert.Equal(new DeviceCredential(9007199254740993, "fixture", 7), issued.Credential);
    }

    [Fact]
    public async Task PollGoneMapsTo410()
    {
        using var api = Fake(HttpStatusCode.Gone, """{"code":41000,"message":"PAIRING_GONE"}""");
        var error = await Assert.ThrowsAsync<PlatformApiException>(() => api.PollAsync("a","fixture"));
        Assert.Equal(HttpStatusCode.Gone, error.StatusCode);
    }

    [Fact]
    public async Task DeviceCallsUseDeviceScheme()
    {
        using var api = Fake(HttpStatusCode.OK,
            """{"code":0,"data":{"deviceId":5,"boundUserId":7,"deviceName":"A","source":null}}""",
            request =>
            {
                Assert.Equal("Device fixture", request.Headers.Authorization?.ToString());
                Assert.False(request.Headers.Contains("Cookie"));
            });
        Assert.Equal(7, (await api.GetMeAsync("fixture")).BoundUserId);
    }

    [Theory]
    [InlineData("""{"deviceId":5,"boundUserId":7}""")]
    [InlineData("""{"deviceId":0,"boundUserId":7,"source":null}""")]
    [InlineData("""{"deviceId":5,"boundUserId":7,"source":{}}""")]
    public async Task IncompleteMeCannotAuthorizeCleanup(string data)
    {
        using var api = Fake(HttpStatusCode.OK, "{\"code\":0,\"data\":" + data + "}");
        await Assert.ThrowsAsync<InvalidDataException>(()=>api.GetMeAsync("fixture"));
    }

    [Fact]
    public async Task RevokedIsTyped()
    {
        using var api = Fake(HttpStatusCode.Unauthorized, """{"code":40100,"message":"DEVICE_REVOKED"}""");
        var error = await Assert.ThrowsAsync<PlatformApiException>(() => api.GetMeAsync("fixture"));
        Assert.Equal("DEVICE_REVOKED", error.Code);
    }

    [Fact]
    public async Task CurrentUserForwardsCookiesOnly()
    {
        using var api = Fake(HttpStatusCode.Unauthorized, """{"code":40100}""", request =>
        {
            Assert.Equal("SESSION=fixture", request.Headers.GetValues("Cookie").Single());
            Assert.Null(request.Headers.Authorization);
        });
        Assert.Null(await api.GetCurrentUserAsync("SESSION=fixture"));
    }

    [Fact]
    public async Task RedirectIsNotTreatedAsLogout()
    {
        using var api = Fake(HttpStatusCode.Redirect, "<html>");
        await Assert.ThrowsAsync<PlatformApiException>(() => api.GetCurrentUserAsync("SESSION=fixture"));
    }
}
