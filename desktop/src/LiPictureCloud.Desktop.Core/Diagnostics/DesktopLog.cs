using System.Globalization;
using System.Net;
using LiPictureCloud.Desktop.Core.Recall;

namespace LiPictureCloud.Desktop.Core.Diagnostics;

public enum DesktopEvent
{
    Started, BackgroundStarted, StartFailed, Activated, Hidden, Exit, WindowStateFailed,
    ExternalOpened, ExternalFailed, NavigationBlocked, NavigationFailed, InstanceFailed,
    AutostartFailed, AutostartEnabled, AutostartDisabled,
    MessageRejected, HandlerFailed, BridgeFailed, CredentialReadFailed,
    AccountStateFailed, SessionChanged, ProbeFailed, SessionVerified, SignedOut,
    SessionExpiredBackgroundContinues, Paired, PairFailed, RecallFailed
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

    public void Write(DesktopEvent name) => Append(name, "");
    public void Failure(DesktopEvent name, Exception error) => Append(name, $" exception={error.GetType().Name}");

    internal void RecallFailed(RecallOp operation, HttpStatusCode? status) =>
        Append(DesktopEvent.RecallFailed, FormattableString.Invariant($" operation={operation} status={(int?)status ?? 0}"));

    public void Write(DesktopEvent name, string key, string value)
    {
        // Only permit WebView2 status names. Never log arbitrary fields, URLs or messages.
        if (name != DesktopEvent.NavigationFailed || key != "status") return;
        if (value is not ("Unknown" or "CertificateCommonNameIsIncorrect" or "CertificateExpired"
            or "ClientCertificateContainsErrors" or "CertificateRevoked" or "CertificateIsInvalid"
            or "ServerUnreachable" or "Timeout" or "ErrorHttpInvalidServerResponse" or "ConnectionAborted"
            or "ConnectionReset" or "Disconnected" or "CannotConnect" or "HostNameNotResolved"
            or "OperationCanceled" or "RedirectFailed" or "UnexpectedError"
            or "ValidAuthenticationCredentialsRequired" or "ValidProxyAuthenticationRequired")) return;
        Append(name, $" status={value}");
    }

    private void Append(DesktopEvent name, string detail) => Append(name.ToString(), detail);

    private void Append(string name, string detail)
    {
        lock (gate)
        {
            try
            {
                Directory.CreateDirectory(directory);
                var now = DateTime.Now;
                string file = Path.Combine(directory, now.ToString("'desktop-'yyyyMMdd'.log'", CultureInfo.InvariantCulture));
                File.AppendAllText(file, $"{now:HH:mm:ss.fff} {name}{detail}{Environment.NewLine}");
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        }
    }

    private readonly Dictionary<string,long> previewFailures = [];
    internal void PreviewFailed(bool thumb, string reason)
    {
        if (reason is not ("account" or "source" or "root" or "missing" or "changed" or "format" or "decode")) return;
        lock (gate)
        {
            long now = Environment.TickCount64;
            if (previewFailures.TryGetValue(reason,out var last) && now-last < 60000) return;
            previewFailures[reason] = now;
            Append("preview_failed", $" kind={(thumb ? "thumb" : "original")} reason={reason}");
        }
    }

    public void ConfirmationDeferralExpired(int count) =>
        Append("confirm_deferral_expired", FormattableString.Invariant($" count={count}"));

    public void WebViewRetry(int attempt)
    {
        if (attempt is >= 2 and <= 5)
            Append("webview2_start_retry", $" attempt={attempt}");
    }
}
