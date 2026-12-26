using System.Text.Json;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Recall;

namespace LiPictureCloud.Desktop.Core.Tests.Recall;

public class RecallCallTests
{
    [Theory]
    [InlineData(RecallOp.Create, "null")]
    [InlineData(RecallOp.Create, "[]")]
    [InlineData(RecallOp.Create, "{}")]
    [InlineData(RecallOp.Create, """{"query":"  \n"}""")]
    [InlineData(RecallOp.Create, """{"query":12}""")]
    [InlineData(RecallOp.Create, """{"query":"q","url":"other"}""")]
    [InlineData(RecallOp.Get, """{"searchId":"q","view":"one","cursor":0,"method":"PUT"}""")]
    [InlineData(RecallOp.Get, """{"searchId":"q","view":"ONE","cursor":0}""")]
    [InlineData(RecallOp.Get, """{"searchId":"../search","view":"one","cursor":0}""")]
    [InlineData(RecallOp.Get, """{"searchId":"a\n","view":"one","cursor":0}""")]
    [InlineData(RecallOp.Get, """{"searchId":"a%2Fb","view":"one","cursor":0}""")]
    [InlineData(RecallOp.Get, """{"searchId":"q","view":"many","cursor":1.5}""")]
    [InlineData(RecallOp.Get, """{"searchId":"q","view":"many","cursor":"1"}""")]
    [InlineData(RecallOp.Get, """{"searchId":"q","view":"many","cursor":-1}""")]
    [InlineData(RecallOp.Get, """{"searchId":"q","view":"many","cursor":10001}""")]
    [InlineData(RecallOp.Get, """{"searchId":"q","view":"many"}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"1","searchId":"q","headers":{}}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"1","searchId":"q","rev":null}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"1","searchId":"q","note":false}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"1","searchId":"q","rev":"0"}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"1","searchId":"q","rev":"9223372036854775808"}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":1,"searchId":"q"}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"01","searchId":"q"}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"9223372036854775808","searchId":"q"}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"1","searchId":""}""")]
    [InlineData(RecallOp.KeepPut, """{"assetId":"1","searchId":"a?rev=1"}""")]
    [InlineData(RecallOp.KeepPatch, """{"assetId":"1","note":"n","rev":"1","userId":"7"}""")]
    [InlineData(RecallOp.KeepPatch, """{"assetId":"1","rev":"1"}""")]
    [InlineData(RecallOp.KeepPatch, """{"assetId":"1","note":"n"}""")]
    [InlineData(RecallOp.KeepPatch, """{"assetId":"1","note":null,"rev":1}""")]
    [InlineData(RecallOp.KeepDelete, """{"assetId":"1","rev":"1","note":""}""")]
    [InlineData(RecallOp.KeepDelete, """{"assetId":"1","rev":"1\n"}""")]
    [InlineData(RecallOp.KeepDelete, """{"assetId":"-1","rev":"2"}""")]
    [InlineData(RecallOp.KeepDelete, """{"assetId":"1","rev":"02"}""")]
    [InlineData(RecallOp.KeepDelete, """{"assetId":"1"}""")]
    public async Task InvalidParametersNeverGetToSender(RecallOp op, string payload)
    {
        var dispatcher = new BridgeDispatcher(new("https://fixture.invalid"));
        int sends = 0;
        dispatcher.RegisterRequest("op", p =>
        {
            RecallCall.Parse(op, p);
            return Task.FromResult<object?>(++sends);
        });
        var reply = await dispatcher.HandleAsync("https://fixture.invalid/",
            $$"""{"id":"1","type":"op","payload":{{payload}}}""");
        Assert.Equal("""{"id":"1","ok":false,"data":null,"error":"BAD_MESSAGE"}""", reply);
        Assert.Equal(0, sends);
    }

    [Fact]
    public void StandaloneParserAlsoRejectsDuplicateFields()
    {
        var data = JsonSerializer.Deserialize<JsonElement>("""{"query":"a","query":"b"}""");
        Assert.Equal("BAD_MESSAGE", Assert.Throws<BridgeError>(() => RecallCall.Parse(RecallOp.Create, data)).Code);
    }

    [Theory]
    [InlineData("""{"id":"1","type":"recallCreate","payload":{"query":"a","query":"b"}}""")]
    [InlineData("""{"id":"1","type":"recallCreate","url":"elsewhere","payload":{"query":"a"}}""")]
    [InlineData("""{"id":"1","type":"recallCreate","headers":{},"payload":{"query":"a"}}""")]
    public async Task InvalidEnvelopeIsRejectedBeforeRoutingWithoutTrustingItsId(string json)
    {
        var dispatcher = new BridgeDispatcher(new("https://fixture.invalid"));
        int calls = 0;
        dispatcher.RegisterRequest("recallCreate", _ => Task.FromResult<object?>(++calls));
        string? reply = await dispatcher.HandleAsync("https://fixture.invalid/", json);
        Assert.Equal(0, calls);
        Assert.Equal("""{"id":null,"ok":false,"data":null,"error":"BAD_MESSAGE"}""", reply);
    }

    [Fact]
    public async Task PanelRequestsAndAllFourTopLevelNotificationsKeepTheirOriginalEnvelopes()
    {
        const string site = "https://fixture.invalid/";
        var dispatcher = new BridgeDispatcher(new(site.TrimEnd('/')));
        var events = new List<string>();
        foreach (string name in new[] { "sessionChanged", "recallSubscribe", "recallReady", "recallUnsubscribe" })
            dispatcher.Register(name, payload =>
            {
                events.Add(name);
                return Task.FromResult<object?>(null);
            });
        Assert.Null(await dispatcher.HandleAsync(site, """{"type":"sessionChanged","payload":{"reason":"login"}}"""));
        Assert.Null(await dispatcher.HandleAsync(site, """{"type":"recallSubscribe","payload":{}}"""));
        Assert.Null(await dispatcher.HandleAsync(site, """{"type":"recallReady","payload":{"challenge":"n"}}"""));
        Assert.Null(await dispatcher.HandleAsync(site, """{"type":"recallUnsubscribe","payload":{"challenge":"n"}}"""));
        Assert.Equal(["sessionChanged", "recallSubscribe", "recallReady", "recallUnsubscribe"], events);
        foreach (string name in new[] { "hello","pair","pickFolder","enableSource","status","removeSource","retryFailed","pause","resume" })
        {
            dispatcher.RegisterRequest(name, _ => Task.FromResult<object?>(true));
            string message = JsonSerializer.Serialize(new { id = "panel", type = name, payload = new { } });
            Assert.Equal("""{"id":"panel","ok":true,"data":true,"error":null}""", await dispatcher.HandleAsync(site, message));
        }
    }

    [Fact]
    public void LimitsCountUnicodeScalarsAndKeepIntegralIdsAsStrings()
    {
        const string max = "9223372036854775807";
        string query = string.Concat(Enumerable.Repeat("😀", 200));
        string note = string.Concat(Enumerable.Repeat("😀", 256));
        string searchId = new('a', 128);
        static RecallCall Parse(RecallOp op, object data) => RecallCall.Parse(op, JsonSerializer.SerializeToElement(data));
        Assert.False(Parse(RecallOp.Create, new { query = " " + query + " " }).Writes);
        Assert.False(Parse(RecallOp.Get, new { searchId, view = "many", cursor = 10000 }).Writes);
        Assert.True(Parse(RecallOp.KeepPut, new { assetId = max, searchId, note, rev = max }).Writes);
        Assert.True(Parse(RecallOp.KeepPatch, new { assetId = max, note, rev = max }).Writes);
        Assert.True(Parse(RecallOp.KeepDelete, new { assetId = max, rev = max }).Writes);
        Assert.Throws<BridgeError>(() => Parse(RecallOp.Create, new { query = query + "a" }));
        Assert.Throws<BridgeError>(() => Parse(RecallOp.KeepPut, new { assetId = max, searchId, note = note + "a" }));
        Assert.Throws<BridgeError>(() => Parse(RecallOp.Get, new { searchId = searchId + "b", view = "one", cursor = 0 }));
        Assert.Throws<BridgeError>(() => Parse((RecallOp)99, new { query }));
        Assert.Throws<BridgeError>(() => RecallCall.Parse(RecallOp.Create, default));
    }
}
