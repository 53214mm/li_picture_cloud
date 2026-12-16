using LiPictureCloud.Desktop.Core.Api;
using LiPictureCloud.Desktop.Core.Diagnostics;

namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed class SessionProbe(PlatformClient client, Func<Task<string>> readCookies, DesktopLog log)
{
    public async Task<AccountState> ProbeAsync()
    {
        try
        {
            string cookies = await readCookies();
            return new(await client.GetCurrentUserAsync(cookies));
        }
        catch (Exception error)
        {
            log.Failure(DesktopEvent.ProbeFailed, error);
            return AccountState.Failed;
        }
    }
}
