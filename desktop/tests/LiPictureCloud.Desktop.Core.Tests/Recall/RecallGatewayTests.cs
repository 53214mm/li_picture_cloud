using System.Net;
using System.Text;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Config;
using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Recall;

namespace LiPictureCloud.Desktop.Core.Tests.Recall;

public class RecallGatewayTests : IDisposable
{
    private const string Origin = "https://fixture.invalid:8443";
    private const string Device = "fixture-device-secret";
    private const string Cookie = "SID=fixture-cookie";
    private const string Query = "查询样例";
    private const string Note = "测试备注";
    private const string Item = """
        {"assetId":"9007199254740993","queryText":"查询样例","note":"测试备注",
         "keptAt":"2026-12-20T08:00:00Z","rev":"12","internal":"server-only","token":"not-for-ui"}
        """;
    private const string Asset = "9007199254740993";
    private readonly DirectoryInfo temp = Directory.CreateTempSubdirectory();
    private readonly AccountCoordinator accounts;
    private readonly Transport wire = new();
    private readonly PlatformClient api;
    private readonly RecallGateway gateway;
    private readonly DesktopLog log;
    private ulong page = 1;
    private int probe, verify;
    private readonly List<string> cookieUrls = [];
    private Func<Task<string>> readCookies = () => Task.FromResult(Cookie);

    public RecallGatewayTests()
    {
        var paths = new LocalPaths(SiteKey.Test, temp.FullName);
        accounts = new(paths);
        log = new(paths.Logs);
        api = new PlatformClient(Origin, wire);
        gateway = new(accounts, api, url =>
        {
            cookieUrls.Add(url);
            return readCookies();
        }, log);
        gateway.SessionInvalid += () => probe++;
        gateway.DeviceCheckRequested += () => verify++;
    }

    private sealed class Transport : HttpMessageHandler
    {
        public int Calls;
        public Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> Handle =
            (_, _) => Task.FromResult(Json(200, 0, """{"searchId":"ok","future":[1,2]}"""));

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            Calls++;
            return Handle(request, token);
        }
    }

    private static HttpResponseMessage Json(int status, int code, string data = "null", string message = "") =>
        new((HttpStatusCode)status)
        {
            Content = new StringContent($$"""{"code":{{code}},"message":{{JsonSerializer.Serialize(message)}},"data":{{data}}}""",
                Encoding.UTF8, "application/json")
        };

    private Task Observe(long? id, string? change = null) =>
        accounts.RefreshAsync(() => Task.FromResult(new AccountState(id)), change);

    private async Task Bind()
    {
        await Observe(7);
        accounts.Bind(new(3, Device, 7));
    }

    private static RecallCall Call(RecallOp op, string? payload = null) =>
        RecallCall.Parse(op, JsonSerializer.Deserialize<JsonElement>(payload ?? (op switch
        {
            RecallOp.Create => """{"query":"  查询样例  "}""",
            RecallOp.Get => """{"searchId":"a_1-Z","view":"many","cursor":10000}""",
            RecallOp.KeepPut => """{"assetId":"9007199254740993","searchId":"a_1-Z","note":"测试备注","rev":"10"}""",
            RecallOp.KeepPatch => """{"assetId":"9007199254740993","note":null,"rev":"10"}""",
            _ => """{"assetId":"9007199254740993","rev":"10"}"""
        })));

    private Task<object?> Invoke(RecallOp op, string? payload = null) =>
        gateway.InvokeAsync(Call(op, payload), () => page, default);

    private static JsonElement Web(object? value) => JsonSerializer.SerializeToElement(value, JsonSerializerOptions.Web);

    private static void CheckView(JsonElement view)
    {
        Assert.Equal(5, view.EnumerateObject().Count());
        Assert.Equal(Asset, view.GetProperty("assetId").GetString());
        Assert.Equal(Query, view.GetProperty("queryText").GetString());
        Assert.Equal(Note, view.GetProperty("note").GetString());
        Assert.Equal("12", view.GetProperty("rev").GetString());
        Assert.Equal("2026-12-20T08:00:00Z", view.GetProperty("keptAt").GetString());
    }

    [Theory]
    [InlineData(RecallOp.Create, "POST", "recall/searches", """{"query":"查询样例"}""")]
    [InlineData(RecallOp.Get, "GET", "recall/searches/a_1-Z?view=many&cursor=10000", null)]
    [InlineData(RecallOp.KeepPut, "PUT", "recall/keeps/9007199254740993",
        """{"searchId":"a_1-Z","note":"测试备注","rev":"10"}""")]
    [InlineData(RecallOp.KeepPatch, "PATCH", "recall/keeps/9007199254740993", """{"note":null,"rev":"10"}""")]
    [InlineData(RecallOp.KeepDelete, "DELETE", "recall/keeps/9007199254740993?rev=10", null)]
    public async Task OneRequestWithOnlyFixedRouteHeadersAndBody(RecallOp op, string method, string path, string? body)
    {
        await Bind();
        string target = Origin + "/api/" + path;
        wire.Handle = async (request, ct) =>
        {
            Assert.Equal(method, request.Method.Method);
            Assert.Equal(target, request.RequestUri!.AbsoluteUri);
            Assert.Equal(target, Assert.Single(cookieUrls));
            Assert.Equal(["Accept","Cookie","X-LPC-Device"], request.Headers.Select(x => x.Key).Order().ToArray());
            Assert.Equal("application/json", Assert.Single(request.Headers.Accept).MediaType);
            Assert.Equal(Cookie, Assert.Single(request.Headers.GetValues("Cookie")));
            Assert.Equal(Device, Assert.Single(request.Headers.GetValues("X-LPC-Device")));
            if (body == null) Assert.Null(request.Content);
            else
            {
                Assert.Equal("application/json", request.Content!.Headers.ContentType?.MediaType);
                var sent = JsonSerializer.Deserialize<JsonElement>(await request.Content.ReadAsStringAsync(ct));
                Assert.True(JsonElement.DeepEquals(JsonSerializer.Deserialize<JsonElement>(body), sent));
            }
            return Json(200, 0, op switch
            {
                RecallOp.KeepDelete => "true",
                RecallOp.KeepPut or RecallOp.KeepPatch => Item,
                _ => """{"addedLater":[1,2]}"""
            });
        };
        var view = Web(await Invoke(op));
        Assert.Equal(1, wire.Calls);
        if (!Call(op).Writes) Assert.Equal(2, view.GetProperty("addedLater").GetArrayLength());
        else if (op == RecallOp.KeepDelete) Assert.True(view.GetBoolean());
        else CheckView(view);
    }

    [Theory]
    [InlineData("", null)]
    [InlineData(",\"note\":null", "null")]
    [InlineData(",\"note\":\"\"", "\"\"")]
    [InlineData(",\"note\":\" x \"", "\" x \"")]
    public async Task PutPreservesMissingNullEmptyAndExactText(string field, string? expected)
    {
        await Bind();
        wire.Handle = async (request, ct) =>
        {
            var json = JsonSerializer.Deserialize<JsonElement>(await request.Content!.ReadAsStringAsync(ct));
            Assert.Equal("a", json.GetProperty("searchId").GetString());
            Assert.False(json.TryGetProperty("rev", out _));
            Assert.Equal(expected != null, json.TryGetProperty("note", out var note));
            if (expected != null) Assert.Equal(expected, note.GetRawText());
            return Json(200, 0, Item);
        };
        await Invoke(RecallOp.KeepPut, $$"""{"assetId":"9007199254740993","searchId":"a"{{field}}}""");
        Assert.Equal(1, wire.Calls);
    }

    [Fact]
    public async Task UnverifiedUnboundOtherAccountAndExpiredAreNotReady()
    {
        async Task Blocked() => Assert.Equal("NOT_READY", (await Assert.ThrowsAsync<BridgeError>(
            () => Invoke(RecallOp.Get))).Code);
        await Blocked();
        await Observe(7);
        await Blocked();
        Assert.Throws<InvalidOperationException>(() => accounts.Bind(new(3, Device, 8)));
        await Bind();
        await Observe(null);
        Assert.NotNull(accounts.Credential);
        await Blocked();
        await Observe(8, "login");
        await Blocked();
        Assert.Empty(cookieUrls);
        Assert.Equal(0, wire.Calls);
    }

    [Fact]
    public async Task NoCookieMeansNoHttpOrFallback()
    {
        await Bind();
        readCookies = () => Task.FromResult("");
        Assert.Equal("NOT_LOGGED_IN", (await Assert.ThrowsAsync<BridgeError>(() => Invoke(RecallOp.KeepPut))).Code);
        Assert.Equal(0, wire.Calls);
        Assert.Equal(0, probe);
    }

    private async Task Invalidate(string how)
    {
        switch (how)
        {
            case "login": await Observe(8, "login"); break;
            case "same": await Observe(7, "login"); break;
            case "expire": await Observe(null); break;
            case "logout": await Observe(null, "logout"); break;
            case "revoke": Assert.True(accounts.Forget(7, accounts.Credential!)); break;
            case "rebind": accounts.Bind(new(3, Device, 7)); break; // equal value, different instance
            case "navigate": page++; break;
            default: throw new ArgumentOutOfRangeException(nameof(how));
        }
    }

    [Theory]
    [InlineData("login")]
    [InlineData("same")]
    [InlineData("expire")]
    [InlineData("logout")]
    [InlineData("revoke")]
    [InlineData("rebind")]
    [InlineData("navigate")]
    public async Task IdentityChangesDuringCookieReadPreventSending(string how)
    {
        await Bind();
        var pending = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        readCookies = () => pending.Task;
        var inFlight = Invoke(RecallOp.KeepPut);
        Assert.Single(cookieUrls);
        await Invalidate(how);
        pending.SetResult(Cookie);
        var error = await Assert.ThrowsAsync<BridgeError>(() => inFlight);
        Assert.Equal("ACCOUNT_CHANGED", error.Code);
        Assert.Null(error.Details);
        Assert.Equal(0, wire.Calls);
    }

    [Theory]
    [InlineData("login", 200)]
    [InlineData("same", 409)]
    [InlineData("expire", 200)]
    [InlineData("logout", 409)]
    [InlineData("revoke", 200)]
    [InlineData("rebind", 401)]
    [InlineData("navigate", 404)]
    [InlineData("login", 0)]
    [InlineData("revoke", 0)]
    [InlineData("navigate", 0)]
    public async Task StaleSuccessConflictOrExceptionNeverReturnsDataOrTriggersRecheck(string how, int status)
    {
        await Bind();
        var pending = new TaskCompletionSource<HttpResponseMessage>(TaskCreationOptions.RunContinuationsAsynchronously);
        wire.Handle = (_, _) => pending.Task;
        var inFlight = Invoke(RecallOp.KeepPut);
        Assert.Equal(1, wire.Calls);
        await Invalidate(how);
        if (status == 0) pending.SetException(new HttpRequestException(Note));
        else pending.SetResult(Json(status, status == 200 ? 0 : status * 100, Item,
            status == 404 ? "NOT_FOUND" : "KEEP_CHANGED"));
        var error = await Assert.ThrowsAsync<BridgeError>(() => inFlight);
        Assert.Equal("ACCOUNT_CHANGED", error.Code);
        Assert.Null(error.Details);
        Assert.Equal(0, probe + verify);
        Assert.Equal(1, wire.Calls);
    }

    [Fact]
    public async Task LateCookieExceptionDoesNotEscapeAfterNavigation()
    {
        await Bind();
        readCookies = () => { page++; throw new InvalidOperationException(Cookie); };
        var error = await Assert.ThrowsAsync<BridgeError>(() => Invoke(RecallOp.Get));
        Assert.Equal("ACCOUNT_CHANGED", error.Code);
        Assert.Null(error.Details);
        Assert.Equal(0, wire.Calls);
    }

    [Fact]
    public async Task LimitEightIncludesPendingCookieReadsAndSlotIsReleasedAfterFailure()
    {
        await Bind();
        var block = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        readCookies = () => block.Task;
        var calls = Enumerable.Range(0, 8).Select(_ => Invoke(RecallOp.Get)).ToArray();
        Assert.Equal("BUSY", (await Assert.ThrowsAsync<BridgeError>(() => Invoke(RecallOp.Create))).Code);
        Assert.Equal(8, cookieUrls.Count);
        Assert.Equal(0, wire.Calls);
        block.SetResult("");
        foreach (var call in calls) await Assert.ThrowsAsync<BridgeError>(() => call);
        readCookies = () => Task.FromResult(Cookie);
        await Invoke(RecallOp.Get);
        Assert.Equal(1, wire.Calls);
    }

    [Theory]
    [InlineData(RecallOp.Create, 400, 40000, "输入过长", "BAD_REQUEST", true)]
    [InlineData(RecallOp.Get, 500, 50001, "今日达到上限", "SEARCH_FAILED", true)]
    [InlineData(RecallOp.Get, 500, 50000, "diagnostic", "REQUEST_FAILED", false)]
    [InlineData(RecallOp.Get, 404, 40400, "expired", "SEARCH_EXPIRED", false)]
    [InlineData(RecallOp.Get, 401, 40100, "expired", "NOT_LOGGED_IN", false)]
    [InlineData(RecallOp.KeepPut, 401, 40100, "NOT_LOGGED_IN", "NOT_LOGGED_IN", false)]
    [InlineData(RecallOp.KeepPut, 400, 40000, "BAD_REQUEST", "BAD_REQUEST", false)]
    [InlineData(RecallOp.KeepPut, 404, 40400, "SEARCH_EXPIRED", "SEARCH_EXPIRED", false)]
    [InlineData(RecallOp.KeepPatch, 404, 40400, "NOT_FOUND", "NOT_FOUND", false)]
    [InlineData(RecallOp.KeepPatch, 429, 42900, "KEEP_DAILY_LIMIT", "KEEP_DAILY_LIMIT", false)]
    [InlineData(RecallOp.KeepPut, 503, 50300, "RETRY_LATER", "RETRY_LATER", false)]
    [InlineData(RecallOp.KeepDelete, 500, 50001, "internal", "REQUEST_FAILED", false)]
    [InlineData(RecallOp.KeepDelete, 404, 40400, "untrusted", "REQUEST_FAILED", false)]
    public async Task OnlyBusinessErrorsHaveDetailsAndSideEffects(RecallOp op, int status, int code,
        string message, string expected, bool showMessage)
    {
        await Bind();
        wire.Handle = (_, _) => Task.FromResult(Json(status, code, Item, message));
        var error = await Assert.ThrowsAsync<BridgeError>(() => Invoke(op));
        Assert.Equal(expected, error.Code);
        if (showMessage) Assert.Equal(message, Web(error.Details).GetProperty("message").GetString());
        else Assert.Null(error.Details);
        Assert.Equal(status == 401 ? 1 : 0, probe);
        Assert.Equal(expected == "NOT_FOUND" ? 1 : 0, verify);
        Assert.Equal(1, wire.Calls);
    }

    [Fact]
    public async Task OversizeSearchMessageIsOmitted()
    {
        await Bind();
        wire.Handle = (_, _) => Task.FromResult(Json(500, 50001, Item, new string('x', 201)));
        var error = await Assert.ThrowsAsync<BridgeError>(() => Invoke(RecallOp.Create));
        Assert.Equal("SEARCH_FAILED", error.Code);
        Assert.Null(error.Details);
    }

    [Theory]
    [InlineData(RecallOp.KeepPut, true)]
    [InlineData(RecallOp.KeepPut, false)]
    [InlineData(RecallOp.KeepPatch, false)]
    [InlineData(RecallOp.KeepDelete, false)]
    public async Task ConflictUsesDirectDataWhenPresentAndDoesNotRetry(RecallOp op, bool hasRecord)
    {
        await Bind();
        wire.Handle = (_, _) => Task.FromResult(Json(409, 40900, hasRecord ? Item : "null", "KEEP_CHANGED"));
        var error = await Assert.ThrowsAsync<BridgeError>(() => Invoke(op));
        Assert.Equal("KEEP_CHANGED", error.Code);
        if (hasRecord)
        {
            var data = Web(error.Details);
            Assert.Single(data.EnumerateObject());
            CheckView(data.GetProperty("current"));
            Assert.DoesNotContain(Note, error.ToString());
        }
        else Assert.Null(error.Details);
        Assert.Equal(1, wire.Calls);
    }

    [Theory]
    [InlineData(200)]
    [InlineData(409)]
    public async Task RejectsDifferentAssetEvenInConflict(int status)
    {
        await Bind();
        wire.Handle = (_, _) => Task.FromResult(Json(status, status == 200 ? 0 : 40900,
            Item.Replace(Asset, "99"), "KEEP_CHANGED"));
        var error = await Assert.ThrowsAsync<BridgeError>(() => Invoke(RecallOp.KeepPut));
        Assert.Equal("INVALID_RESPONSE", error.Code);
        Assert.Null(error.Details);
    }

    [Theory]
    [InlineData(302, "application/json", """{"code":0,"data":true}""")]
    [InlineData(307, "application/json", """{"code":0,"data":true}""")]
    [InlineData(200, "text/html", "<html/>")]
    [InlineData(200, "text/html", """{"code":0,"data":true}""")]
    [InlineData(200, "application/json", "")]
    [InlineData(200, "application/json", "{}")]
    [InlineData(200, "application/json", """{"data":true}""")]
    [InlineData(200, "application/json", """{"code":0,"data":null}""")]
    [InlineData(200, "application/json", """{"code":0,"data":false}""")]
    [InlineData(204, "application/json", "")]
    public async Task InvalidResponseCannotSucceedOrRedirect(int status, string mime, string body)
    {
        await Bind();
        wire.Handle = (_, _) =>
        {
            var result = new HttpResponseMessage((HttpStatusCode)status) { Content = new StringContent(body, Encoding.UTF8, mime) };
            result.Headers.Location = new Uri("https://elsewhere.invalid/");
            return Task.FromResult(result);
        };
        var error = await Assert.ThrowsAsync<BridgeError>(() => Invoke(RecallOp.KeepDelete));
        Assert.Equal("INVALID_RESPONSE", error.Code);
        Assert.Null(error.Details);
        Assert.Equal(1, wire.Calls);
    }

    [Theory]
    [InlineData(RecallOp.Create, "RETRY_LATER")]
    [InlineData(RecallOp.Get, "RETRY_LATER")]
    [InlineData(RecallOp.KeepPut, "RESULT_UNKNOWN")]
    [InlineData(RecallOp.KeepPatch, "RESULT_UNKNOWN")]
    [InlineData(RecallOp.KeepDelete, "RESULT_UNKNOWN")]
    public async Task DisconnectDoesNotRetryOrLeakDiagnosticData(RecallOp op, string expected)
    {
        await Bind();
        string secret = $"{Device} {Cookie} {Query} {Note}";
        wire.Handle = (_, _) => throw new HttpRequestException(secret);
        var error = await Assert.ThrowsAsync<BridgeError>(() => Invoke(op));
        Assert.Equal(expected, error.Code);
        Assert.Null(error.Details);
        Assert.Equal(1, wire.Calls);
        var reply = new RecallReply(HttpStatusCode.BadRequest, 40000, secret, Web(new { secret }));
        var logs = string.Join("", temp.GetFiles("*.log", SearchOption.AllDirectories).Select(f => File.ReadAllText(f.FullName)));
        Assert.Contains("RecallFailed", logs);
        Assert.Contains(op.ToString(), logs);
        foreach (string text in new[] { Note, Query, Device, Cookie, Asset })
            Assert.DoesNotContain(text, $"{Call(op)} {reply} {error} {logs}");
    }

    [Theory]
    [InlineData(RecallOp.Get, "RETRY_LATER")]
    [InlineData(RecallOp.KeepPut, "RESULT_UNKNOWN")]
    public async Task RecallHasItsOwnDeadlineAndDoesNotRetry(RecallOp op, string expected)
    {
        await Bind();
        Assert.Equal(TimeSpan.FromSeconds(20), PlatformTimeouts.Default.Recall);
        using var transport = new Transport();
        using var client = new PlatformClient(Origin, transport,
            PlatformTimeouts.Default with { Recall = TimeSpan.FromMilliseconds(100) });
        var shortDeadline = new RecallGateway(accounts, client, _ => Task.FromResult(Cookie));
        transport.Handle = async (_, token) =>
        {
            await Task.Delay(Timeout.Infinite, token);
            throw new InvalidOperationException();
        };
        var error = await Assert.ThrowsAsync<BridgeError>(() =>
            shortDeadline.InvokeAsync(Call(op), () => page, default).WaitAsync(TimeSpan.FromSeconds(4)));
        Assert.Equal(expected, error.Code);
        Assert.Equal(1, transport.Calls);
    }

    public void Dispose()
    {
        api.Dispose();
        temp.Delete(true);
    }
}
