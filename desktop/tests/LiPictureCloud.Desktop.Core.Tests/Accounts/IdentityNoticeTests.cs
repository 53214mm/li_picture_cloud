using LiPictureCloud.Desktop.Core.Accounts;

namespace LiPictureCloud.Desktop.Core.Tests.Accounts;

public class IdentityNoticeTests
{
    [Fact]
    public void RoutineChecksOnlyNotifyOnChangesOfVerifiedAccountOrDevice()
    {
        var notice = new IdentityNotice();
        Assert.False(notice.ShouldPush(null, null, false));
        Assert.True(notice.ShouldPush(7, null, false));
        Assert.False(notice.ShouldPush(7, null, false));
        Assert.True(notice.ShouldPush(7, 3, false));
        Assert.False(notice.ShouldPush(7, 3, false));
        Assert.True(notice.ShouldPush(null, 3, false)); // expired, still bound
        Assert.True(notice.ShouldPush(7, 3, false));
        Assert.True(notice.ShouldPush(8, 4, false));
        Assert.True(notice.ShouldPush(8, null, false));
        Assert.True(notice.ShouldPush(null, null, false));
        Assert.False(notice.ShouldPush(null, null, false));
    }

    [Fact]
    public void ExplicitSessionChangeAlwaysFinishesWithANoticeEvenForSameUserOrFailedProbe()
    {
        var notice = new IdentityNotice();
        Assert.True(notice.ShouldPush(null, null, true));
        Assert.True(notice.ShouldPush(7, 3, true));
        Assert.True(notice.ShouldPush(7, 3, true));
        Assert.False(notice.ShouldPush(7, 3, false));
        Assert.True(notice.ShouldPush(null, null, true));
        Assert.True(notice.ShouldPush(null, null, true));
        Assert.False(notice.ShouldPush(null, null, false));
    }
}
