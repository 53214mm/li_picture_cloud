namespace LiPictureCloud.Desktop.Core.Accounts;

public readonly record struct AccountState(long? UserId, bool ProbeFailed = false)
{
    public static AccountState Failed => new(null, true);
}
