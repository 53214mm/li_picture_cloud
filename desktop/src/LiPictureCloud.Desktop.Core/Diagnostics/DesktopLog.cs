using System.Globalization;

namespace LiPictureCloud.Desktop.Core.Diagnostics;

public enum DesktopEvent
{
    Started, BackgroundStarted, StartFailed, Activated, Hidden, Exit, WindowStateFailed,
    ExternalOpened, ExternalFailed, NavigationBlocked, NavigationFailed, InstanceFailed,
    AutostartFailed, AutostartEnabled, AutostartDisabled,
    MessageRejected, HandlerFailed, BridgeFailed
}

public sealed class DesktopLog(string directory)
{
    private readonly object gate = new();

    public void Cleanup()
    {
        try
        {
            if (!Directory.Exists(directory)) return;
            foreach (string file in Directory.EnumerateFiles(directory, "desktop-????????.log"))
            {
                if (DateTime.TryParseExact(Path.GetFileName(file), "'desktop-'yyyyMMdd'.log'",
                        CultureInfo.InvariantCulture, DateTimeStyles.None, out var day) &&
                    day < DateTime.Today.AddDays(-7)) File.Delete(file);
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
    }

    public void Write(DesktopEvent name) => Append(name, null);
    public void Failure(DesktopEvent name, Exception error) => Append(name, error.GetType());

    private void Append(DesktopEvent name, Type? exceptionType)
    {
        lock (gate)
        {
            try
            {
                Directory.CreateDirectory(directory);
                var now = DateTime.Now;
                string file = Path.Combine(directory, now.ToString("'desktop-'yyyyMMdd'.log'", CultureInfo.InvariantCulture));
                string detail = exceptionType == null ? "" : $" exception={exceptionType.Name}";
                File.AppendAllText(file, $"{now:HH:mm:ss.fff} {name}{detail}{Environment.NewLine}");
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        }
    }
}
