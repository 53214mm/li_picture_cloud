using LiPictureCloud.Desktop.Core.Accounts;

namespace LiPictureCloud.Desktop.Core.Api;

internal sealed record ApiResponse<T>(int Code, string? Message, T? Data);
public sealed record DeviceInfo(long DeviceId, string DeviceName, long BoundUserId);
public sealed record PairingTicket(string PairingId, string UserCode, string PollSecret, int ExpiresIn)
{
    public override string ToString() => "PairingTicket[redacted]";
}
public sealed record PollResult(DeviceCredential? Credential)
{
    public bool Pending => Credential is null;
}
