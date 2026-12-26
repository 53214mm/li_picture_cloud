using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Diagnostics;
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

    [Fact]
    public async Task BusinessErrorsKeepExistingWireFormatWhenNoDetailsAreProvided()
    {
        d.Register("old", _ => throw new BridgeError("NOT_LOGGED_IN"));
        Assert.Equal("""{"id":"7","ok":false,"data":null,"error":"NOT_LOGGED_IN"}""",
            await d.HandleAsync(Site, """{"id":"7","type":"old"}"""));
    }

    [Fact]
    public async Task BusinessErrorCarriesOnlyTheProvidedDetails()
    {
        d.RegisterRequest("write", _ => throw new BridgeError("KEEP_CHANGED",
            new { Current = new { Rev = "9007199254740993" } }));
        Assert.Equal("""{"id":"7","ok":false,"data":{"current":{"rev":"9007199254740993"}},"error":"KEEP_CHANGED"}""",
            await d.HandleAsync(Site, """{"id":"7","type":"write"}"""));
    }

    [Theory]
    [InlineData("""{"type":"write"}""")]
    [InlineData("""{"id":null,"type":"write"}""")]
    [InlineData("""{"id":"","type":"write"}""")]
    [InlineData("""{"id":"  ","type":"write"}""")]
    public async Task RequestsWithoutUsableIdAreRejectedBeforeCallingHandler(string message)
    {
        var dir = Directory.CreateTempSubdirectory();
        try
        {
            var bridge = new BridgeDispatcher(new NavigationPolicy("https://test.lipicturecloud.com"), new DesktopLog(dir.FullName));
            int calls = 0;
            bridge.RegisterRequest("write", _ => Task.FromResult<object?>(++calls));
            Assert.Null(await bridge.HandleAsync(Site, message));
            Assert.Equal(0, calls);
            Assert.EndsWith(" MessageRejected", Assert.Single(File.ReadLines(Assert.Single(dir.GetFiles()).FullName)));
            Assert.Equal("""{"id":"7","ok":true,"data":1,"error":null}""",
                await bridge.HandleAsync(Site, """{"id":"7","type":"write"}"""));
            Assert.Equal(1, calls);
        }
        finally { dir.Delete(true); }
    }

    [Theory]
    [InlineData("""{"id":123,"type":"write"}""")]
    [InlineData("""{"id":null,"id":"7","type":"write"}""")]
    [InlineData("""{"type":"other","id":"7","type":"write"}""")]
    public async Task MalformedRequestEnvelopeCannotTriggerWrites(string message)
    {
        int calls = 0;
        d.RegisterRequest("write", _ => Task.FromResult<object?>(++calls));
        Assert.Contains("BAD_MESSAGE", await d.HandleAsync(Site, message));
        Assert.Equal(0, calls);
    }
}
