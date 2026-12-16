using System.Text.Json;
using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop.Core.Bridge;

public sealed class BridgeDispatcher(NavigationPolicy policy, DesktopLog? log = null)
{
    private readonly Dictionary<string, Func<JsonElement, Task<object?>>> handlers = new();
    private static readonly JsonSerializerOptions Json = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase };

    public void Register(string type, Func<JsonElement, Task<object?>> handler) => handlers.Add(type, handler);

    public async Task<string?> HandleAsync(string sourceUri, string json)
    {
        if (!policy.IsSiteOrigin(sourceUri))
        {
            log?.Write(DesktopEvent.MessageRejected);
            return null;
        }

        BridgeMessage? request;
        try { request = JsonSerializer.Deserialize<BridgeMessage>(json, Json); }
        catch (JsonException) { return Reply(null, null, "BAD_MESSAGE"); }
        if (string.IsNullOrWhiteSpace(request?.Type))
            return Reply(request?.Id, null, "BAD_MESSAGE");

        bool notify = string.IsNullOrEmpty(request.Id);
        if (!handlers.TryGetValue(request.Type, out var handler))
            return notify ? null : Reply(request.Id, null, "UNKNOWN_TYPE");

        try
        {
            var data = await handler(request.Payload);
            return notify ? null : Reply(request.Id, data, null);
        }
        catch (BridgeError error)
        {
            return notify ? null : Reply(request.Id, null, error.Code);
        }
        catch (Exception error)
        {
            log?.Failure(DesktopEvent.HandlerFailed, error);
            return notify ? null : Reply(request.Id, null, "INTERNAL");
        }
    }

    private static string Reply(string? id, object? data, string? error) =>
        JsonSerializer.Serialize(new BridgeReply(id, error == null, data, error), Json);
}
