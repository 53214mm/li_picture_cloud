namespace LiPictureCloud.Desktop.Core.Accounts;

public sealed class AccountWorkspace(LocalPaths paths, long userId)
{
    public string Root { get; } = paths.UserDir(userId);
    public string CredentialFile => Path.Combine(Root, "device.bin");

    // The authorized image folder is never a cleanup target. Do not follow junctions.
    internal void ClearIndex()
    {
        if (!Directory.Exists(Root)) return;
        if (!Ingest.ImageFiles.SafeRoot(Root)) throw new IOException();
        foreach (var file in new[] { "index.db", "index.db-wal", "index.db-shm" })
            File.Delete(Path.Combine(Root, file));
        string thumbs = Path.Combine(Root, "thumbs");
        if (!Directory.Exists(thumbs)) return;
        if (!Ingest.ImageFiles.SafeRoot(thumbs)) throw new IOException();
        foreach (string file in Directory.EnumerateFiles(thumbs)) File.Delete(file);
        Directory.Delete(thumbs);
    }
}
