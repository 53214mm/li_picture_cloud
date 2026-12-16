using LiPictureCloud.Desktop.Core.Accounts;
using LiPictureCloud.Desktop.Core.Bridge;
using LiPictureCloud.Desktop.Core.Api;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class SourceHandlers(LocalPaths paths, AccountCoordinator accounts, IDeviceClient api,
    Func<string?> pick, Action<bool> autostart, Action start)
{
    private readonly string dataDirectory = Directory.GetParent(paths.Root)!.FullName;
    private FolderEstimate? selected;
    private long generation;
    private bool picking;

    private void Verify(long expected)
    {
        if (expected != accounts.Generation || accounts.ActiveUserId is not long user || !accounts.PreviewAllowedFor(user))
            throw new BridgeError("ACCOUNT_CHANGED");
    }

    public void ClearSelection() => selected = null;

    public async Task<FolderEstimate?> PickAsync(CancellationToken token = default)
    {
        if (picking) throw new BridgeError("PICK_IN_PROGRESS");
        generation = accounts.Generation;
        Verify(generation);
        selected = null;
        picking = true;
        try
        {
            // Return from WebView2's message callback before entering the modal WinForms loop.
            await Task.Yield();
            token.ThrowIfCancellationRequested();
            Verify(generation);
            var path = pick();
            if (path == null) return null;
            var estimate = await Task.Run(() =>
            {
                if (!FolderRules.Allowed(path, dataDirectory)) throw new BridgeError("FOLDER_NOT_ALLOWED");
                return FolderRules.Estimate(path, ImageFiles.Enumerate(path).TakeWhile(_ => !token.IsCancellationRequested));
            }, token);
            token.ThrowIfCancellationRequested();
            Verify(generation);
            return selected = estimate;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        { throw new BridgeError("FOLDER_NOT_ALLOWED"); }
        finally { picking = false; }
    }

    public async Task<long> EnableAsync(string path, bool enableAutostart, CancellationToken token = default)
    {
        var credential = accounts.Credential ?? throw new BridgeError("NOT_PAIRED");
        var expected = generation;
        Verify(expected);
        if (selected is not { } choice || !string.Equals(choice.Path, path, StringComparison.OrdinalIgnoreCase) ||
            !FolderRules.Allowed(choice.Path, dataDirectory))
            throw new BridgeError("FOLDER_NOT_ALLOWED");
        selected = null;
        SourceAuthorization result;
        try { result = await api.PutSourceAsync(credential.Token, choice.Path, choice.ImageCount, token); }
        catch (PlatformApiException e) { throw new BridgeError(e.Code); }
        token.ThrowIfCancellationRequested();
        Verify(expected);
        try { autostart(enableAutostart); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException)
        { throw new BridgeError("AUTOSTART_FAILED"); }
        finally { start(); }
        return result.SourceId;
    }
}
