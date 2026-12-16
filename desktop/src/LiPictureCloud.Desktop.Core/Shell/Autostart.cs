using LiPictureCloud.Desktop.Core.Config;
using Microsoft.Win32;

namespace LiPictureCloud.Desktop.Core.Shell;

public interface IRunKey
{
    string? Read(string name);
    void Write(string name, string command);
    void Delete(string name);
}

public sealed class RegistryRunKey : IRunKey
{
    private const string Run = @"Software\Microsoft\Windows\CurrentVersion\Run";

    public string? Read(string name)
    {
        using var key = Registry.CurrentUser.OpenSubKey(Run);
        return key?.GetValue(name) as string;
    }

    public void Write(string name, string command)
    {
        using var key = Registry.CurrentUser.CreateSubKey(Run);
        key.SetValue(name, command, RegistryValueKind.String);
    }

    public void Delete(string name)
    {
        using var key = Registry.CurrentUser.OpenSubKey(Run, writable: true);
        key?.DeleteValue(name, throwOnMissingValue: false);
    }
}

public sealed class Autostart(IRunKey key, string executable, SiteKey site, bool isDebugBuild = false)
{
    private readonly string name = site == SiteKey.Prod
        ? "LiPictureCloud" : $"LiPictureCloud.{site.ToString().ToLowerInvariant()}";
    private readonly string command = $"\"{executable}\" --background" +
        (site == SiteKey.Prod && !isDebugBuild ? "" : $" --site {site.ToString().ToLowerInvariant()}");

    public bool IsEnabled => string.Equals(key.Read(name), command, StringComparison.OrdinalIgnoreCase);
    public void Enable() => key.Write(name, command);
    public void Disable() => key.Delete(name);
}
