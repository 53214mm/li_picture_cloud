using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using LiPictureCloud.Desktop.Core.Accounts;

namespace LiPictureCloud.Desktop.Core.Api;

public interface IPairingClient
{
    Task<PairingTicket> CreateAsync(string deviceName, CancellationToken token = default);
    Task<PollResult> PollAsync(string pairingId, string pollSecret, CancellationToken token = default);
}

public sealed class PlatformClient : IPairingClient, IDisposable
{
    private readonly HttpClient http;
    private sealed record User(long Id);
    private sealed record Issue(long DeviceId, string DeviceToken, long BoundUserId)
    {
        public override string ToString() => "Issue[redacted]";
    }

    public PlatformClient(string origin, HttpMessageHandler? handler = null)
    {
        http = new HttpClient(handler ?? new SocketsHttpHandler
        {
            UseCookies = false,
            AllowAutoRedirect = false,
            PooledConnectionLifetime = TimeSpan.FromMinutes(5)
        })
        {
            BaseAddress = new Uri(origin.TrimEnd('/') + "/api/"),
            Timeout = TimeSpan.FromSeconds(30)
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
        return (await SendAsync<DeviceInfo>(request, token)).Data;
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

    private async Task<(HttpStatusCode Status, T Data)> SendAsync<T>(HttpRequestMessage request, CancellationToken token)
    {
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
        using var response = await http.SendAsync(request, token);
        ApiResponse<T>? body;
        try { body = await response.Content.ReadFromJsonAsync<ApiResponse<T>>(cancellationToken: token); }
        catch (JsonException) { throw new PlatformApiException(response.StatusCode, "INVALID_RESPONSE"); }
        if (!response.IsSuccessStatusCode || body?.Code != 0 || body.Data is null)
        {
            var status = body?.Code == 40100 && response.IsSuccessStatusCode
                ? HttpStatusCode.Unauthorized : response.StatusCode;
            string code = body?.Message is "DEVICE_REVOKED" or "DEVICE_UNAUTHORIZED" or "PAIRING_GONE"
                or "NOT_LOGGED_IN" or "TOO_MANY_PAIRINGS" ? body.Message : "REQUEST_FAILED";
            throw new PlatformApiException(status, code);
        }
        return (response.StatusCode, body.Data);
    }

    public void Dispose() => http.Dispose();
}
