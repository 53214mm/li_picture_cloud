using System.Net;
using System.Text;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Diagnostics;

namespace LiPictureCloud.Desktop.Core.Recall;

public interface IRecallClient
{
    string RecallUrl(RecallCall call);
    Task<RecallReply> SendRecallAsync(RecallCall call, string cookies, string deviceToken, CancellationToken token);
}

public sealed record RecallReply(HttpStatusCode Status, int Code, string? Message, JsonElement? Data)
{
    public override string ToString() => $"RecallReply[{(int)Status}]";
}

public sealed class RecallGateway(AccountCoordinator accounts, IRecallClient client,
    Func<string, Task<string>> readCookies, DesktopLog? log = null)
{
    private int pending;
    public event Action? SessionInvalid;
    public event Action? DeviceCheckRequested;

    // This runs on the WebView UI thread. Even a rebind with identical values ends the old request.
    public async Task<object?> InvokeAsync(RecallCall call, Func<ulong> document, CancellationToken token)
    {
        if (accounts.VerifiedUserId is not long user || accounts.Credential is not { } credential ||
            credential.BoundUserId != user) throw new BridgeError("NOT_READY");
        if (pending >= 8) throw new BridgeError("BUSY");

        long generation = accounts.Generation;
        ulong page = document();
        bool Current() => !token.IsCancellationRequested && accounts.Generation == generation &&
            accounts.VerifiedUserId == user && ReferenceEquals(accounts.Credential, credential) && document() == page;
        bool sent = false;
        HttpStatusCode? status = null;
        pending++;
        try
        {
            RecallReply reply;
            try
            {
                token.ThrowIfCancellationRequested();
                string cookies = await readCookies(client.RecallUrl(call)).WaitAsync(token);
                if (!Current()) throw new BridgeError("ACCOUNT_CHANGED");
                if (string.IsNullOrWhiteSpace(cookies)) throw new BridgeError("NOT_LOGGED_IN");
                sent = true;
                reply = await client.SendRecallAsync(call, cookies, credential.Token, token);
                status = reply.Status;
            }
            catch (Exception) when (!Current()) { throw new BridgeError("ACCOUNT_CHANGED"); }
            catch (PlatformApiException error)
            {
                status = error.StatusCode;
                throw new BridgeError("INVALID_RESPONSE");
            }
            catch (Exception error) when (error is HttpRequestException or IOException or TimeoutException or OperationCanceledException)
            {
                throw new BridgeError(sent && call.Writes ? "RESULT_UNKNOWN" : "RETRY_LATER");
            }

            if (!Current()) throw new BridgeError("ACCOUNT_CHANGED");
            return ConvertReply(call, reply);
        }
        catch (BridgeError error)
        {
            log?.RecallFailed(call.Op, status);
            if (error.Code == "NOT_LOGGED_IN" && status == HttpStatusCode.Unauthorized) SessionInvalid?.Invoke();
            if (error.Code == "NOT_FOUND") DeviceCheckRequested?.Invoke();
            throw;
        }
        finally { pending--; }
    }

    private static object ConvertReply(RecallCall call, RecallReply reply)
    {
        if (reply.Status == HttpStatusCode.OK && reply.Code == 0)
        {
            if (call.Op == RecallOp.KeepDelete)
                return reply.Data is { ValueKind: JsonValueKind.True } ? true : throw Invalid();
            if (reply.Data is not { ValueKind: JsonValueKind.Object } data) throw Invalid();
            return call.Writes ? Project(call, data) : data;
        }
        if (reply.Status == HttpStatusCode.Unauthorized) throw new BridgeError("NOT_LOGGED_IN");
        if (!call.Writes)
        {
            string code = reply.Status switch
            {
                HttpStatusCode.BadRequest => "BAD_REQUEST",
                HttpStatusCode.NotFound => "SEARCH_EXPIRED",
                _ when reply.Code == 50001 => "SEARCH_FAILED",
                _ => "REQUEST_FAILED"
            };
            if (code is "BAD_REQUEST" or "SEARCH_FAILED" && reply.Message is { Length: > 0 } message &&
                message.EnumerateRunes().Count() <= 200)
                throw new BridgeError(code, new { message });
            throw new BridgeError(code);
        }

        // Only the server's normal-card PUT conflict may include the caller's current record.
        if (reply.Status == HttpStatusCode.Conflict && reply.Message == "KEEP_CHANGED")
        {
            if (call.Op == RecallOp.KeepPut && reply.Data is { ValueKind: not JsonValueKind.Null } current)
                throw new BridgeError("KEEP_CHANGED", new { current = Project(call, current) });
            throw new BridgeError("KEEP_CHANGED");
        }
        throw new BridgeError((reply.Status, reply.Message) switch
        {
            (HttpStatusCode.BadRequest, "BAD_REQUEST") => "BAD_REQUEST",
            (HttpStatusCode.NotFound, "SEARCH_EXPIRED") => "SEARCH_EXPIRED",
            (HttpStatusCode.NotFound, "NOT_FOUND") => "NOT_FOUND",
            (HttpStatusCode.TooManyRequests, "KEEP_DAILY_LIMIT") => "KEEP_DAILY_LIMIT",
            (HttpStatusCode.ServiceUnavailable, "RETRY_LATER") => "RETRY_LATER",
            _ => "REQUEST_FAILED"
        });
    }

    private sealed record KeepView(string AssetId, string QueryText, string KeptAt, string? Note, string Rev)
    {
        public override string ToString() => "KeepView[redacted]";
    }

    private static KeepView Project(RecallCall call, JsonElement item)
    {
        string Text(string key) => item.TryGetProperty(key, out var property) && property.ValueKind == JsonValueKind.String
            ? property.GetString()! : throw Invalid();
        if (item.ValueKind != JsonValueKind.Object || Text("assetId") != call.AssetId ||
            !item.TryGetProperty("note", out var note) || note.ValueKind is not (JsonValueKind.Null or JsonValueKind.String))
            throw Invalid();
        string rev = Text("rev");
        if (!RecallCall.IsId(rev)) throw Invalid();
        return new(call.AssetId!, Text("queryText"), Text("keptAt"), note.GetString(), rev);
    }

    private static BridgeError Invalid() => new("INVALID_RESPONSE");
}
