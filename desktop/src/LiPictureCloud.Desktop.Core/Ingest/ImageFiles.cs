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
    public static bool CanRead(string root, string path)
    {
        if (!Inside(root, path) || !IsImage(path)) return false;
        try
        {
            var current = Path.GetFullPath(path);
            while (!current.Equals(root, StringComparison.OrdinalIgnoreCase))
            {
                if ((File.GetAttributes(current) & Excluded) != 0) return false;
                current = Path.GetDirectoryName(current) ?? throw new IOException();
            }
            return SafeRoot(root);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return false; }
    }

    public static bool SafeRoot(string root)
    {
        for (var dir = new DirectoryInfo(root); dir != null; dir = dir.Parent)
            if (!dir.Exists || dir.Attributes.HasFlag(FileAttributes.ReparsePoint)) return false;
        return true;
    }
}
