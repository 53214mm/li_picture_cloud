using LiPictureCloud.Desktop.Core.Accounts;

namespace LiPictureCloud.Desktop.Core.Api;

internal sealed record ApiResponse<T>(int Code, string? Message, T? Data);
public sealed record DeviceInfo(long DeviceId, string DeviceName, long BoundUserId, DeviceSource? Source = null);
public sealed record DeviceSource(long Id, string FolderPath, string Status, long ReadyCount)
{
    public override string ToString() => "DeviceSource[redacted]";
}
public sealed record SourceAuthorization(long SourceId, string Status, bool Adopted);
public sealed record PairingTicket(string PairingId, string UserCode, string PollSecret, int ExpiresIn)
{
    public override string ToString() => "PairingTicket[redacted]";
}
public sealed record PollResult(DeviceCredential? Credential)
{
    public bool Pending => Credential is null;
}
