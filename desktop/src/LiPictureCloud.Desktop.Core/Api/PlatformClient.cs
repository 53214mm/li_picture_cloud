using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Ingest;
using LiPictureCloud.Desktop.Core.Recall;

namespace LiPictureCloud.Desktop.Core.Api;

public interface IPairingClient
{
    Task<PairingTicket> CreateAsync(string deviceName, CancellationToken token = default);
    Task<PollResult> PollAsync(string pairingId, string pollSecret, CancellationToken token = default);
}

public interface IDeviceClient
{
    Task DeleteAssetAsync(string deviceToken, long assetId, CancellationToken token);
    Task DeleteSourceAsync(string deviceToken, CancellationToken token);
    Task<DeviceInfo> GetMeAsync(string deviceToken, CancellationToken token);
    Task<SourceAuthorization> PutSourceAsync(string deviceToken, string path, int count, CancellationToken token);
    Task PatchSourceAsync(string deviceToken, string status, CancellationToken token);
    Task<long> UploadAssetAsync(string deviceToken, IndexedContent item, PreparedImage image, CancellationToken token);
    Task<Dictionary<string,long>> LookupAsync(string deviceToken, string[] hashes, CancellationToken token);
}

public sealed record PlatformTimeouts(TimeSpan Normal, TimeSpan RemoveSource, TimeSpan Upload)
{
    public TimeSpan Recall { get; init; } = TimeSpan.FromSeconds(20);
    public static PlatformTimeouts Default { get; } =
        new(TimeSpan.FromSeconds(30), TimeSpan.FromSeconds(60), TimeSpan.FromSeconds(120));
}

public sealed class PlatformClient : IPairingClient, IDeviceClient, IRecallClient, IDisposable
{
    private readonly PlatformTimeouts limits;
    private readonly HttpClient http;
    private sealed record User(long Id);
    private sealed record Issue(long DeviceId, string DeviceToken, long BoundUserId)
    {
        public override string ToString() => "Issue[redacted]";
    }

    public PlatformClient(string origin, HttpMessageHandler? handler = null, PlatformTimeouts? timeouts = null)
    {
        limits = timeouts ?? PlatformTimeouts.Default;
        http = new HttpClient(handler ?? new SocketsHttpHandler
        {
            UseCookies = false,
            AllowAutoRedirect = false,
            PooledConnectionLifetime = TimeSpan.FromMinutes(5)
        })
        {
            BaseAddress = new Uri(origin.TrimEnd('/') + "/api/"),
            Timeout = Timeout.InfiniteTimeSpan
        };
    }

    public async Task<long?> GetCurrentUserAsync(string cookies, CancellationToken token = default)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, "user/current");
        if (cookies.Length > 0) request.Headers.Add("Cookie", cookies);
        try
        {
            var (_, user) = await SendAsync<User>(request, token);
            return user.Id > 0 ? user.Id : throw new InvalidDataException();
        }
        catch (PlatformApiException ex) when (ex.StatusCode == HttpStatusCode.Unauthorized) { return null; }
    }

    public async Task<DeviceInfo> GetMeAsync(string deviceToken, CancellationToken token = default)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, "device/me");
        request.Headers.Authorization = new AuthenticationHeaderValue("Device", deviceToken);
        var data = (await SendAsync<JsonElement>(request, token)).Data;
        if (data.ValueKind != JsonValueKind.Object || !data.TryGetProperty("source", out _))
            throw new InvalidDataException();
        try
        {
            var me = data.Deserialize<DeviceInfo>(JsonSerializerOptions.Web);
            if (me is not { DeviceId: > 0, BoundUserId: > 0 } || me.Source is { } source &&
                (source.Id <= 0 || string.IsNullOrWhiteSpace(source.FolderPath) ||
                 source.Status is not ("ACTIVE" or "PAUSED" or "UNAVAILABLE")))
                throw new InvalidDataException();
            return me;
        }
        catch (JsonException e) { throw new InvalidDataException("Invalid device response", e); }
    }

    public async Task<PairingTicket> CreateAsync(string deviceName, CancellationToken token = default)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, "device/pairings")
            { Content = JsonContent.Create(new { deviceName }) };
        return (await SendAsync<PairingTicket>(request, token)).Data;
    }

    public async Task<PollResult> PollAsync(string pairingId, string pollSecret, CancellationToken token = default)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, $"device/pairings/{Uri.EscapeDataString(pairingId)}/token")
            { Content = JsonContent.Create(new { pollSecret }) };
        var (status, data) = await SendAsync<Issue>(request, token);
        if (status == HttpStatusCode.Accepted) return new PollResult(null);
        if (data.DeviceId <= 0 || data.BoundUserId <= 0 || string.IsNullOrWhiteSpace(data.DeviceToken))
            throw new InvalidDataException();
        return new PollResult(new DeviceCredential(data.DeviceId, data.DeviceToken, data.BoundUserId));
    }

    private static HttpRequestMessage DeviceRequest(HttpMethod method, string route, string deviceToken)
    {
        var request = new HttpRequestMessage(method, route);
        request.Headers.Authorization = new AuthenticationHeaderValue("Device", deviceToken);
        return request;
    }

    private sealed record Lookup(Dictionary<string,long> Found);
    private sealed record Result(long AssetId, string Status);

    public async Task<SourceAuthorization> PutSourceAsync(string deviceToken, string path, int count, CancellationToken token)
    {
        using var request = DeviceRequest(HttpMethod.Put, "device/source", deviceToken);
        request.Content = JsonContent.Create(new { folderPath = path, fileCount = count });
        return (await SendAsync<SourceAuthorization>(request, token)).Data;
    }

    public async Task DeleteSourceAsync(string deviceToken, CancellationToken token)
    {
        using var request = DeviceRequest(HttpMethod.Delete, "device/source", deviceToken);
        await SendAsync<object>(request, token, limits.RemoveSource);
    }

    public async Task DeleteAssetAsync(string deviceToken, long assetId, CancellationToken token)
    {
        using var request = DeviceRequest(HttpMethod.Delete, $"device/assets/{assetId}", deviceToken);
        try { await SendAsync<object>(request, token); }
        catch (PlatformApiException e) when (e.StatusCode == HttpStatusCode.NotFound && e.Code == "NOT_FOUND")
        { /* The device API confirmed absence. A routing 404 must be retried. */ }
    }

    public async Task PatchSourceAsync(string deviceToken, string status, CancellationToken token)
    {
        using var request = DeviceRequest(HttpMethod.Patch, "device/source", deviceToken);
        request.Content = JsonContent.Create(new { status });
        await SendAsync<object>(request, token);
    }

    public async Task<Dictionary<string,long>> LookupAsync(string deviceToken, string[] hashes, CancellationToken token)
    {
        using var request = DeviceRequest(HttpMethod.Post, "device/assets/lookup", deviceToken);
        request.Content = JsonContent.Create(new { hashes });
        return (await SendAsync<Lookup>(request, token)).Data.Found ?? throw new InvalidDataException();
    }

    public async Task<long> UploadAssetAsync(string deviceToken, IndexedContent item, PreparedImage image,
        CancellationToken token)
    {
        using var request = DeviceRequest(HttpMethod.Post, "device/assets", deviceToken);
        using var bytes = new MemoryStream();
        using (var json = new Utf8JsonWriter(bytes))
        {
            json.WriteStartObject();
            json.WriteString("contentHash", item.Hash);
            json.WriteString("fileName", item.FileName);
            json.WriteString("capturedAt", new DateTime(item.CapturedAt, DateTimeKind.Utc));
            json.WriteNumber("width", image.Width);
            json.WriteNumber("height", image.Height);
            json.WriteString("ocrText", image.OcrText.AsSpan(0, Math.Min(20000, image.OcrText.Length)));
            json.WriteBase64String("image", image.Jpeg);
            json.WriteEndObject();
        }
        if (bytes.Length > 2097152) throw new PreparationException("TOO_LARGE");
        request.Content = new ByteArrayContent(bytes.GetBuffer(), 0, (int)bytes.Length);
        request.Content.Headers.ContentType = new MediaTypeHeaderValue("application/json");
        var result = (await SendAsync<Result>(request, token, limits.Upload)).Data;
        if (result.Status != "READY" || result.AssetId <= 0) throw new InvalidDataException();
        return result.AssetId;
    }

    public string RecallUrl(RecallCall call) => new Uri(http.BaseAddress!, call.Route).AbsoluteUri;

    public async Task<RecallReply> SendRecallAsync(RecallCall call, string cookies, string deviceToken,
        CancellationToken token)
    {
        using var request = new HttpRequestMessage(call.Method, RecallUrl(call));
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
        request.Headers.Add("Cookie", cookies);
        request.Headers.Add("X-LPC-Device", deviceToken);
        if (call.Body != null) request.Content = JsonContent.Create(call.Body);

        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(limits.Recall);
        using var response = await http.SendAsync(request, deadline.Token);
        PlatformApiException Invalid() => new(response.StatusCode, "INVALID_RESPONSE");
        if ((int)response.StatusCode is >= 300 and < 400 ||
            !string.Equals(response.Content.Headers.ContentType?.MediaType, "application/json", StringComparison.OrdinalIgnoreCase))
            throw Invalid();
        try
        {
            var root = await response.Content.ReadFromJsonAsync<JsonElement>(cancellationToken: deadline.Token);
            if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("code", out var code) ||
                code.ValueKind != JsonValueKind.Number || !code.TryGetInt32(out int number)) throw Invalid();
            var message = root.TryGetProperty("message", out var m) && m.ValueKind == JsonValueKind.String
                ? m.GetString() : null;
            return new(response.StatusCode, number, message, root.TryGetProperty("data", out var data) ? data : null);
        }
        catch (Exception e) when (e is JsonException or InvalidOperationException) { throw Invalid(); }
    }

    private async Task<(HttpStatusCode Status, T Data)> SendAsync<T>(HttpRequestMessage request,
        CancellationToken token, TimeSpan? timeout = null)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(timeout ?? limits.Normal);
        try { return await SendCoreAsync<T>(request, deadline.Token); }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested && !token.IsCancellationRequested)
        { throw new TimeoutException(); }
    }

    private async Task<(HttpStatusCode Status, T Data)> SendCoreAsync<T>(HttpRequestMessage request,
        CancellationToken token)
    {
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
        using var response = await http.SendAsync(request, token);
        if (response.StatusCode == HttpStatusCode.NoContent &&
            (request.Method == HttpMethod.Patch || request.Method == HttpMethod.Delete))
            return (response.StatusCode, default!);
        if (request.Method == HttpMethod.Delete && response.IsSuccessStatusCode)
            throw new PlatformApiException(response.StatusCode, "INVALID_RESPONSE");
        var retry = response.Headers.RetryAfter?.Delta is TimeSpan delay
            ? (int?)Math.Clamp(delay.TotalSeconds, 1, 86400) : null;
        ApiResponse<T>? body;
        try { body = await response.Content.ReadFromJsonAsync<ApiResponse<T>>(cancellationToken: token); }
        catch (JsonException) { throw new PlatformApiException(response.StatusCode, "INVALID_RESPONSE", retry); }
        if (!response.IsSuccessStatusCode || body?.Code != 0 || body.Data is null)
        {
            var status = body?.Code == 40100 && response.IsSuccessStatusCode
                ? HttpStatusCode.Unauthorized : response.StatusCode;
            string code = body?.Message is "DEVICE_REVOKED" or "DEVICE_UNAUTHORIZED" or "PAIRING_GONE"
                or "NOT_LOGGED_IN" or "TOO_MANY_PAIRINGS" or "SOURCE_EXISTS" or "SOURCE_NOT_ACTIVE"
                or "BUSY" or "QUOTA_EXCEEDED" or "MODEL_REJECTED" or "BAD_UPLOAD" or "BODY_TOO_LARGE"
                or "RETRY_LATER" or "NOT_FOUND" ? body.Message : "REQUEST_FAILED";
            throw new PlatformApiException(status, code, retry);
        }
        return (response.StatusCode, body.Data);
    }

    public void Dispose() => http.Dispose();
}
