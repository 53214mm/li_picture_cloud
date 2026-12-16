using System.Text.Json;

namespace LiPictureCloud.Desktop.Core.Bridge;

public sealed record BridgeMessage(string? Id, string? Type, JsonElement Payload);
internal sealed record BridgeReply(string? Id, bool Ok, object? Data, string? Error);
