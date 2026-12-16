using LiPictureCloud.Desktop.Core.Config;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop.Core.Tests.Shell;

public class AutostartTests
{
    readonly FakeRunKey key = new();

    [Fact]
    public void DebugStartupRetainsExplicitProductionSite()
    {
        new Autostart(key, @"C:\app.exe", SiteKey.Prod, isDebugBuild: true).Enable();
        var args = key.Values["LiPictureCloud"].Split('"')[2].Trim().Split(' ');
        var parsed = DesktopOptions.Parse(args, isDebugBuild: true);
        Assert.Equal(SiteKey.Prod, parsed.Site);
        Assert.True(parsed.Background);
    }

    [Fact] public void EnableWritesQuotedPathWithBackgroundFlag()
    {
        new Autostart(key, @"C:\Program Files\LiPictureCloud\LiPictureCloud.exe", SiteKey.Prod).Enable();
        Assert.Equal("\"C:\\Program Files\\LiPictureCloud\\LiPictureCloud.exe\" --background", key.Values["LiPictureCloud"]);
    }
    [Fact] public void NonProductionSiteIsWrittenUnderItsOwnName()
    {
        new Autostart(key, @"C:\a.exe", SiteKey.Test).Enable();
        Assert.Equal("\"C:\\a.exe\" --background --site test", key.Values["LiPictureCloud.test"]);
    }
    [Fact] public void DisableRemovesAndIsIdempotent()
    {
        var a = new Autostart(key, @"C:\a.exe", SiteKey.Prod);
        a.Enable(); a.Disable(); a.Disable();
        Assert.False(a.IsEnabled);
    }
    [Fact] public void EnabledOnlyWhenPathMatchesCurrentExe()
    {
        key.Values["LiPictureCloud"] = "\"D:\\old\\LiPictureCloud.exe\" --background";   // 旧位置残留
        Assert.False(new Autostart(key, @"C:\new\LiPictureCloud.exe", SiteKey.Prod).IsEnabled);
    }

    [Fact]
    public void DevelopmentIsIndependentOfProduction()
    {
        var dev = new Autostart(key, @"C:\app.exe", SiteKey.Dev);
        var prod = new Autostart(key, @"C:\app.exe", SiteKey.Prod);
        prod.Enable();
        dev.Enable();
        Assert.EndsWith("--background --site dev", key.Values["LiPictureCloud.dev"]);
        Assert.True(dev.IsEnabled);
        dev.Disable();
        Assert.True(prod.IsEnabled);
    }

    private sealed class FakeRunKey : IRunKey
    {
        public Dictionary<string, string> Values { get; } = new();
        public string? Read(string name) => Values.GetValueOrDefault(name);
        public void Write(string name, string command) => Values[name] = command;
        public void Delete(string name) => Values.Remove(name);
    }
}
