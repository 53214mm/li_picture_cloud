namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed class IdentityNotice
{
    private (long? UserId, long? DeviceId) previous;

    public bool ShouldPush(long? verifiedUserId, long? deviceId, bool sessionChanged)
    {
        var current = (verifiedUserId, deviceId);
        // An explicit session event put the page on hold, even for a same-account login.
        if (!sessionChanged && current == previous) return false;
        previous = current;
        return true;
    }
}
