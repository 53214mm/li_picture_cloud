namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed class StabilityGate(Func<int, CancellationToken, Task>? delay = null)
{
    public async Task<bool> WaitAsync(string path, CancellationToken token = default)
    {
        (long Size, long Time)? last = null;
        int stable = 0;
        for (int elapsed = 0; elapsed <= 30000; elapsed += 500)
        {
            token.ThrowIfCancellationRequested();
            try
            {
                var file = new FileInfo(path);
                if (!file.Exists) return false;
                var sample = (file.Length, file.LastWriteTimeUtc.Ticks);
                stable = last == sample ? stable + 500 : 0;
                last = sample;
                if (stable >= 2000)
                {
                    using var stream = FileHasher.Open(path);
                    return true;
                }
            }
            catch (IOException ex) when (ex.HResult == unchecked((int)0x80070020)) { }
            if (elapsed < 30000) await (delay ?? Task.Delay)(500, token);
        }
        return false;
    }
}
