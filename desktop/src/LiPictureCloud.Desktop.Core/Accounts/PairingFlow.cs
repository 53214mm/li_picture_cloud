using System.Net;
using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Bridge;

namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed record PairingStart(string? UserCode, string DeviceName, long? DeviceId, Task<long> Completion)
{
    public override string ToString() => "PairingStart[redacted]";
}

public sealed class PairingFlow(AccountCoordinator accounts, IPairingClient client,
    Func<TimeSpan>? clock = null, Func<TimeSpan, CancellationToken, Task>? wait = null)
{
    private readonly Func<TimeSpan> now = clock ?? (() => TimeSpan.FromMilliseconds(Environment.TickCount64));
    private readonly Func<TimeSpan, CancellationToken, Task> delay = wait ?? Task.Delay;
    private long? running;

    public async Task<PairingStart> StartAsync(CancellationToken token = default)
    {
        if (accounts.ActiveUserId is not long user || !accounts.PreviewAllowedFor(user))
            throw new BridgeError("NOT_LOGGED_IN");
        string name = Environment.MachineName;
        if (accounts.Credential is { } existing)
            return new(null, name, existing.DeviceId, Task.FromResult(existing.DeviceId));

        long generation = accounts.Generation;
        if (running == generation) throw new BridgeError("PAIRING_IN_PROGRESS");
        running = generation;
        try
        {
            var ticket = await client.CreateAsync(name, token);
            CheckCurrent(user, generation);
            return new(ticket.UserCode, name, null, PollAsync(ticket, user, generation, token));
        }
        catch
        {
            if (running == generation) running = null;
            throw;
        }
    }

    private async Task<long> PollAsync(PairingTicket ticket, long user, long generation, CancellationToken token)
    {
        try
        {
            var deadline = now() + TimeSpan.FromSeconds(Math.Clamp(ticket.ExpiresIn, 0, 600));
            while (now() < deadline)
            {
                await delay(TimeSpan.FromSeconds(2), token);
                CheckCurrent(user, generation);
                if (now() >= deadline) break;
                var result = await client.PollAsync(ticket.PairingId, ticket.PollSecret, token);
                token.ThrowIfCancellationRequested();
                CheckCurrent(user, generation);
                if (now() >= deadline) break;
                if (result.Credential is not { } credential) continue;
                if (credential.BoundUserId != user) throw new BridgeError("PAIRED_BY_OTHER_USER");
                accounts.Bind(credential);
                return credential.DeviceId;
            }
            throw new BridgeError("PAIRING_EXPIRED");
        }
        catch (PlatformApiException ex) when (ex.StatusCode == HttpStatusCode.Gone)
        {
            throw new BridgeError("PAIRING_EXPIRED");
        }
        finally
        {
            if (running == generation) running = null;
        }
    }

    private void CheckCurrent(long user, long generation)
    {
        if (accounts.Generation != generation || !accounts.PreviewAllowedFor(user))
            throw new BridgeError("ACCOUNT_CHANGED");
    }
}
