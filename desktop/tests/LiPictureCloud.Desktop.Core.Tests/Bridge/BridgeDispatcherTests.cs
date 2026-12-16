using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop.Core.Tests.Bridge;

public class BridgeDispatcherTests
{
    readonly BridgeDispatcher d = new(new NavigationPolicy("https://test.lipicturecloud.com"));
    const string Site = "https://test.lipicturecloud.com/space/1";

    public BridgeDispatcherTests() => d.Register("hello", _ => Task.FromResult<object?>(new { version = "1.0.0" }));

    [Fact] public async Task RepliesWithSameId()
    {
        var reply = await d.HandleAsync(Site, """{"id":"7","type":"hello","payload":{}}""");
        Assert.Equal("""{"id":"7","ok":true,"data":{"version":"1.0.0"},"error":null}""", reply);
    }
    [Fact] public async Task IgnoresOtherOrigins()
        => Assert.Null(await d.HandleAsync("https://evil.example/", """{"id":"1","type":"hello"}"""));
    [Fact] public async Task UnknownTypeIsAnError()
        => Assert.Contains("\"error\":\"UNKNOWN_TYPE\"", await d.HandleAsync(Site, """{"id":"1","type":"nope"}"""));
    [Fact] public async Task MalformedJsonIsAnError()
        => Assert.Contains("\"error\":\"BAD_MESSAGE\"", await d.HandleAsync(Site, "{oops"));
    [Fact] public async Task HandlerExceptionDoesNotLeakMessage()
    {
        d.Register("boom", _ => throw new InvalidOperationException("C:\\secret\\path"));
        var reply = await d.HandleAsync(Site, """{"id":"2","type":"boom"}""");
        Assert.Contains("\"error\":\"INTERNAL\"", reply);
        Assert.DoesNotContain("secret", reply);
    }
    [Fact] public async Task BridgeErrorCodeIsPassedThrough()
    {
        d.Register("needLogin", _ => throw new BridgeError("NOT_LOGGED_IN"));
        Assert.Contains("\"error\":\"NOT_LOGGED_IN\"", await d.HandleAsync(Site, """{"id":"3","type":"needLogin"}"""));
    }

    [Theory]
    [InlineData("""{"type":"notify"}""")]
    [InlineData("""{"id":"","type":"notify"}""")]
    [InlineData("""{"id":null,"type":"notify"}""")]
    public async Task NotificationIsHandledWithoutReply(string json)
    {
        bool called = false;
        d.Register("notify", _ => { called = true; return Task.FromResult<object?>(null); });
        Assert.Null(await d.HandleAsync(Site, json));
        Assert.True(called);
    }

    [Fact]
    public async Task BlankFrameCannotCallHandlers()
    {
        bool called = false;
        d.Register("frame", _ => { called = true; return Task.FromResult<object?>(null); });
        Assert.Null(await d.HandleAsync("about:blank", """{"id":"1","type":"frame"}"""));
        Assert.False(called);
    }

    [Theory]
    [InlineData("[]")]
    [InlineData("null")]
    [InlineData("""{"id":"1"}""")]
    [InlineData("""{"id":7,"type":"hello"}""")]
    public async Task WrongShapeIsBadMessage(string json)
        => Assert.Contains("BAD_MESSAGE", await d.HandleAsync(Site, json));

    [Fact]
    public async Task PayloadSurvivesAwaitAndReplyUsesCamelCase()
    {
        d.Register("echo", async payload =>
        {
            await Task.Yield();
            return new { SomeValue = payload.GetProperty("value").GetInt32() };
        });
        var reply = await d.HandleAsync(Site, """{"id":"a","type":"echo","payload":{"value":9}}""");
        Assert.Contains("""{"someValue":9}""", reply);
    }

    [Fact]
    public async Task UnknownNotificationDoesNotSendAnError()
        => Assert.Null(await d.HandleAsync(Site, """{"type":"unknown"}"""));
}
