namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed record DeviceCredential(long DeviceId, string Token, long BoundUserId)
{
    public override string ToString() => "DeviceCredential[redacted]";
}
