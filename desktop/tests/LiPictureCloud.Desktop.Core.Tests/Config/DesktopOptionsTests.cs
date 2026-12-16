using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Tests.Config;

public class DesktopOptionsTests
{
    [Fact] public void ReleaseDefaultsToProduction()
    {
        var o = DesktopOptions.Parse([], isDebugBuild: false);
        Assert.Equal("https://lipicturecloud.com", o.StartUrl);
        Assert.Equal(SiteKey.Prod, o.Site);
        Assert.False(o.Background);
    }
    [Fact] public void DebugDefaultsToDesktopDevServer()
        => Assert.Equal("http://localhost:5174", DesktopOptions.Parse([], isDebugBuild: true).StartUrl);
    [Fact] public void SiteSwitchSelectsTestSite()
    {
        var o = DesktopOptions.Parse(["--site", "test"], isDebugBuild: false);
        Assert.Equal("https://test.lipicturecloud.com", o.StartUrl);
        Assert.Equal(SiteKey.Test, o.Site);
    }
    [Fact] public void CustomUrlOnlyInDebugBuild()
    {
        Assert.Throws<ArgumentException>(() => DesktopOptions.Parse(["--url", "https://example.com"], isDebugBuild: false));
        Assert.Equal("http://localhost:5173", DesktopOptions.Parse(["--url", "http://localhost:5173"], isDebugBuild: true).StartUrl);
    }
    [Fact] public void BackgroundFlag() => Assert.True(DesktopOptions.Parse(["--background"], false).Background);
    [Fact] public void AllowedOriginIsExactlyTheStartOrigin()
    {
        var o = DesktopOptions.Parse(["--site", "test"], false);
        Assert.Equal("https://test.lipicturecloud.com", o.SiteOrigin);
    }
    [Fact] public void UnknownSiteRejected()
        => Assert.Throws<ArgumentException>(() => DesktopOptions.Parse(["--site", "staging"], false));

    [Theory]
    [InlineData("--site")]
    [InlineData("--url")]
    [InlineData("--site test --site prod")]
    [InlineData("--url file:///C:/example")]
    [InlineData("--url https://user@example.com/")]
    [InlineData("--url malformed")]
    [InlineData("--site prod --url http://localhost:5174")]
    public void InvalidArgumentsAreRejected(string args)
        => Assert.Throws<ArgumentException>(() => DesktopOptions.Parse(args.Split(' '), true));

    [Fact]
    public void DebugPathDoesNotBecomePartOfOrigin()
        => Assert.Equal("http://localhost:5174",
            DesktopOptions.Parse(["--url", "http://localhost:5174/space?x=1"], true).SiteOrigin);
}
