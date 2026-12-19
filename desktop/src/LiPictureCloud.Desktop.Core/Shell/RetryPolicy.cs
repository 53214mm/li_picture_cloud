using System.Runtime.InteropServices;

namespace LiPictureCloud.Desktop.Core.Shell;

public static class WebViewStartup
{
    public static IReadOnlyList<TimeSpan> Delays { get; } = Array.AsReadOnly(
        Enumerable.Repeat(TimeSpan.FromSeconds(3), 4).ToArray());

    // ERROR_INVALID_STATE from WebView2 startup when an existing process has exclusive profile access.
    public static bool IsDataFolderBusy(Exception error) =>
        error is COMException { HResult: unchecked((int)0x8007139F) };
}

public static class RetryPolicy
{
    public static async Task RunAsync(Func<Task> operation, Func<Exception,bool> retryable,
        IReadOnlyList<TimeSpan> delays, Func<TimeSpan,Task> delay)
    {
        for (int i = 0; ; i++)
        {
            try { await operation(); return; }
            catch (Exception e) when (i < delays.Count && retryable(e)) { }
            await delay(delays[i]);
        }
    }
}
