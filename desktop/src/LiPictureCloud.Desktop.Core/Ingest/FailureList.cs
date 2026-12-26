namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed record FailureItem(string Name, string? Hint, string Code, bool Retryable)
{
    public override string ToString() => "FailureItem[redacted]";
}

public sealed record FailureList(int Total, int RetryableTotal, IReadOnlyList<FailureItem> Items)
{
    public override string ToString() => "FailureList[redacted]";

    internal static FailureList Create(int total, int retryableTotal,
        IReadOnlyList<(string Path, string Code, bool Retryable)> rows)
    {
        var paths = rows.Select(row => Parts(row.Path)).ToArray();
        var names = paths.ToLookup(parts => parts[^1], StringComparer.OrdinalIgnoreCase);
        var items = paths.Select((parts, i) => new FailureItem(parts[^1], Hint(parts, names[parts[^1]]),
            rows[i].Code, rows[i].Retryable)).ToArray();
        return new(total, retryableTotal, items);
    }

    private static string[] Parts(string relative)
    {
        var parts = relative.Split('\\', '/');
        if (Path.IsPathRooted(relative) || parts.Any(p => p is "" or "." or ".." || p.Contains(':')))
            throw new InvalidDataException();
        return parts;
    }

    // Only reveal one more parent than the longest suffix shared with another visible name.
    private static string? Hint(string[] path, IEnumerable<string[]> sameName)
    {
        int depth = 0;
        foreach (var other in sameName)
        {
            if (ReferenceEquals(path, other)) continue;
            int n = 1; // file name
            while (n < path.Length && n < other.Length &&
                   string.Equals(path[^(n + 1)], other[^(n + 1)], StringComparison.OrdinalIgnoreCase))
                n++;
            depth = Math.Max(depth, n);
        }
        if (depth == 0) return null;
        if (path.Length == 1) return ".";
        depth = Math.Min(depth, path.Length - 1);
        return string.Join(Path.DirectorySeparatorChar, path, path.Length - 1 - depth, depth);
    }
}
