namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed record FolderEstimate(string Path, int ImageCount, int EstSeconds, decimal EstCost, bool Capped)
{
    public override string ToString() => "FolderEstimate[redacted]";
}

public static class FolderRules
{
    public static bool Allowed(string path, string dataDirectory)
    {
        try
        {
            if (!Path.IsPathFullyQualified(path)) return false;
            var root = Path.TrimEndingDirectorySeparator(Path.GetFullPath(path));
            var data = Path.TrimEndingDirectorySeparator(Path.GetFullPath(dataDirectory));
            if (root.Equals(Path.GetPathRoot(root), StringComparison.OrdinalIgnoreCase) ||
                root.Equals(data, StringComparison.OrdinalIgnoreCase) ||
                ImageFiles.Inside(root, data) || ImageFiles.Inside(data, root) || !ImageFiles.SafeRoot(root))
                return false;
            _ = Directory.EnumerateFileSystemEntries(root).Any();
            return true;
        }
        catch (Exception e) when (e is ArgumentException or IOException or UnauthorizedAccessException or NotSupportedException)
        { return false; }
    }

    public static FolderEstimate Estimate(string path, IEnumerable<string> images)
    {
        const int cap = 200000;
        int count = images.Take(cap + 1).Count();
        int n = Math.Min(count, cap);
        return new(path, n, n * 7, Math.Round(n * .0012m, 2), count > cap);
    }
}
