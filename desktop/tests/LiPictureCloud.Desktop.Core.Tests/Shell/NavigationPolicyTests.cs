using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop.Core.Tests.Shell;

public class NavigationPolicyTests
{
    readonly NavigationPolicy p = new("https://test.lipicturecloud.com");

    [Theory]
    [InlineData("https://test.lipicturecloud.com/space/1", NavigationDecision.Allow)]
    [InlineData("about:blank", NavigationDecision.Allow)]
    [InlineData("https://lipicturecloud.com/", NavigationDecision.OpenExternal)]      // 另一个站点：交给系统浏览器
    [InlineData("https://github.com/x", NavigationDecision.OpenExternal)]
    [InlineData("http://test.lipicturecloud.com/", NavigationDecision.OpenExternal)] // 协议不同就是另一个源
    [InlineData("file:///C:/Windows/win.ini", NavigationDecision.Block)]
    [InlineData("javascript:alert(1)", NavigationDecision.Block)]
    public void TopLevel(string uri, NavigationDecision expected) => Assert.Equal(expected, p.TopLevel(uri));

    [Theory]
    [InlineData("https://test.lipicturecloud.com/embed", NavigationDecision.Allow)]
    [InlineData("about:blank", NavigationDecision.Allow)]
    [InlineData("https://example.com/", NavigationDecision.Block)]                    // 框架里的外站一律挡
    public void Frame(string uri, NavigationDecision expected) => Assert.Equal(expected, p.Frame(uri));

    [Fact] public void MessageSourceMustBeSiteOrigin()
    {
        Assert.True(p.IsSiteOrigin("https://test.lipicturecloud.com/recall?x=1"));
        Assert.False(p.IsSiteOrigin("https://test.lipicturecloud.com.evil.com/"));
    }

    [Theory]
    [InlineData("https://test.lipicturecloud.com:8443/")]
    [InlineData("https://test.lipicturecloud.com@other.example/")]
    [InlineData("https://user@test.lipicturecloud.com/")]
    [InlineData("about:blank")]
    [InlineData("data:text/html,hello")]
    [InlineData("/space")]
    public void MessageRejectsOtherAuthoritiesAndOpaqueSources(string value)
        => Assert.False(p.IsSiteOrigin(value));
}
