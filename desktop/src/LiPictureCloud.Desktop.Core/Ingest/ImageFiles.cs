namespace LiPictureCloud.Desktop.Core.Ingest;

public static class ImageFiles
{
    public const long MaxSize = 50L << 20;
    private const FileAttributes Excluded = FileAttributes.Hidden | FileAttributes.System |
        FileAttributes.ReparsePoint | FileAttributes.Temporary;
    private static readonly HashSet<string> Extensions = new(StringComparer.OrdinalIgnoreCase)
        { ".png", ".jpg", ".jpeg", ".bmp", ".gif", ".webp", ".tif", ".tiff" };

    public static bool IsImage(string path) => Extensions.Contains(Path.GetExtension(path));
    public static IEnumerable<string> Enumerate(string root) =>
        Directory.EnumerateFiles(root, "*", new EnumerationOptions
        {
            RecurseSubdirectories = true, IgnoreInaccessible = true, AttributesToSkip = Excluded
        }).Where(IsImage);

    public static bool Inside(string root, string path)
    {
        var relative = Path.GetRelativePath(root, path);
        return !Path.IsPathRooted(relative) && relative != "." && relative != ".." &&
            !relative.StartsWith(".." + Path.DirectorySeparatorChar, StringComparison.Ordinal);
    }

    // Watcher events and old index entries do not inherit EnumerationOptions.
    public enum Access { Available, Missing, Unreadable }
    public static bool CanRead(string root, string path) => Inspect(root,path) == Access.Available;

    public static Access Inspect(string root, string path)
    {
        if (!Inside(root, path) || !IsImage(path) || !SafeRoot(root)) return Access.Unreadable;
        try
        {
            var current = root;
            foreach (string part in Path.GetRelativePath(root,path).Split(Path.DirectorySeparatorChar))
            {
                current = Path.Combine(current,part);
                if ((File.GetAttributes(current) & Excluded) != 0) return Access.Unreadable;
            }
            return Access.Available;
        }
        catch (Exception ex) when (ex is FileNotFoundException or DirectoryNotFoundException)
        { return Access.Missing; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return Access.Unreadable; }
    }

    public static bool SafeRoot(string root)
    {
        for (var dir = new DirectoryInfo(root); dir != null; dir = dir.Parent)
            if (!dir.Exists || dir.Attributes.HasFlag(FileAttributes.ReparsePoint)) return false;
        return true;
    }
}
