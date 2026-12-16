using LiPictureCloud.Desktop.Core.Diagnostics;
using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Tests.Diagnostics;

public class DesktopLogTests
{
    [Fact]
    public void LogsOnlyTheNavigationStatus()
    {
        var dir = Directory.CreateTempSubdirectory();
        try
        {
            var log = new DesktopLog(dir.FullName);
            log.Write(DesktopEvent.NavigationFailed, "status", "ConnectionAborted");
            log.Write(DesktopEvent.NavigationFailed, "url", "https://example.com/");
            log.Write(DesktopEvent.NavigationFailed, "status", "value\r\nextra");
            string line = Assert.Single(File.ReadAllLines(Assert.Single(dir.GetFiles()).FullName));
            Assert.EndsWith(" NavigationFailed status=ConnectionAborted", line);
        }
        finally { dir.Delete(true); }
    }

    [Fact]
    public void WritesDailyFileAndDropsOlderThanSevenDays()
    {
        var dir = Directory.CreateTempSubdirectory();
        try
        {
            string Old(string pattern) => Path.Combine(dir.FullName, pattern);
            var old = Old($"desktop-{DateTime.Today.AddDays(-8):yyyyMMdd}.log");
            var other = Old("desktop-custom.log");
            File.WriteAllText(old, "");
            File.WriteAllText(other, "");
            var log = new DesktopLog(dir.FullName);
            log.Cleanup();
            log.Write(DesktopEvent.Started);
            log.Failure(DesktopEvent.StartFailed, new IOException(@"C:\secret\path"));
            Assert.False(File.Exists(old));
            Assert.True(File.Exists(other));
            string text = File.ReadAllText(Old($"desktop-{DateTime.Today:yyyyMMdd}.log"));
            Assert.Contains("Started", text);
            Assert.Contains("IOException", text);
            Assert.DoesNotContain("secret", text);
        }
        finally { dir.Delete(true); }
    }

    [Fact]
    public void DataIsIsolatedBySite()
    {
        var test = new LocalPaths(SiteKey.Test);
        Assert.EndsWith(Path.Combine("LiPictureCloud", "test", "WebView2"), test.WebView2);
        Assert.NotEqual(test.Logs, new LocalPaths(SiteKey.Prod).Logs);
    }
}
