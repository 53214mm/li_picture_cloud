using System.Globalization;
using System.Text;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Bridge;

namespace LiPictureCloud.Desktop.Core.Recall;

public enum RecallOp { Create, Get, KeepPut, KeepPatch, KeepDelete }

public sealed class RecallCall
{
    private RecallCall(RecallOp op, HttpMethod method, string route, string? assetId = null,
        Dictionary<string, string?>? body = null)
    {
        Op = op;
        Method = method;
        Route = route;
        AssetId = assetId;
        Body = body;
    }

    public RecallOp Op { get; }
    public bool Writes => Op is RecallOp.KeepPut or RecallOp.KeepPatch or RecallOp.KeepDelete;
    internal string? AssetId { get; }
    internal HttpMethod Method { get; }
    internal string Route { get; }
    internal IReadOnlyDictionary<string, string?>? Body { get; }
    public override string ToString() => $"RecallCall[{Op}]";

    internal static bool IsId(string value) =>
        value.Length is >= 1 and <= 19 && value[0] != '0' && value.All(char.IsAsciiDigit) &&
        long.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out _);

    public static RecallCall Parse(RecallOp op, JsonElement payload)
    {
        if (payload.ValueKind != JsonValueKind.Object) throw BadMessage();
        try
        {
            var args = new Dictionary<string, JsonElement>();
            foreach (var field in payload.EnumerateObject())
                if (!args.TryAdd(field.Name, field.Value)) throw BadMessage();

            // Consume each permitted parameter once. Nothing else can flow into the request.
            string Text(string name) => args.Remove(name, out var v) && v.ValueKind == JsonValueKind.String
                ? v.GetString()! : throw BadMessage();
            string Id(string name)
            {
                string id = Text(name);
                return IsId(id) ? id : throw BadMessage();
            }
            string SearchId()
            {
                string id = Text("searchId");
                return id.Length is >= 1 and <= 128 && id.All(c => char.IsAsciiLetterOrDigit(c) || c is '_' or '-')
                    ? id : throw BadMessage();
            }

            RecallCall call;
            switch (op)
            {
                case RecallOp.Create:
                    string query = Text("query").Trim();
                    if (query.Length == 0 || query.EnumerateRunes().Count() > 200) throw BadMessage();
                    call = new(op, HttpMethod.Post, "recall/searches", body: new() { ["query"] = query });
                    break;
                case RecallOp.Get:
                    string search = SearchId(), view = Text("view");
                    if (view is not ("one" or "many") || !args.Remove("cursor", out var number) ||
                        number.ValueKind != JsonValueKind.Number || !number.TryGetInt32(out int cursor) ||
                        cursor is < 0 or > 10000) throw BadMessage();
                    call = new(op, HttpMethod.Get, FormattableString.Invariant($"recall/searches/{search}?view={view}&cursor={cursor}"));
                    break;
                case RecallOp.KeepPut:
                case RecallOp.KeepPatch:
                    string asset = Id("assetId");
                    var body = new Dictionary<string, string?>();
                    if (op == RecallOp.KeepPut) body["searchId"] = SearchId();
                    if (args.Remove("note", out var note))
                    {
                        if (note.ValueKind is not (JsonValueKind.String or JsonValueKind.Null)) throw BadMessage();
                        string? text = note.GetString();
                        if (text != null && text.EnumerateRunes().Count() > 256) throw BadMessage();
                        body["note"] = text;
                    }
                    else if (op == RecallOp.KeepPatch) throw BadMessage();
                    if (op == RecallOp.KeepPatch || args.ContainsKey("rev")) body["rev"] = Id("rev");
                    call = new(op, op == RecallOp.KeepPut ? HttpMethod.Put : HttpMethod.Patch,
                        $"recall/keeps/{asset}", asset, body);
                    break;
                case RecallOp.KeepDelete:
                    string target = Id("assetId");
                    call = new(op, HttpMethod.Delete, $"recall/keeps/{target}?rev={Id("rev")}", target);
                    break;
                default:
                    throw BadMessage();
            }
            return args.Count == 0 ? call : throw BadMessage();
        }
        catch (InvalidOperationException) { throw BadMessage(); } // malformed Unicode in a JSON string
    }

    private static BridgeError BadMessage() => new("BAD_MESSAGE");
}
