using System.IO.Pipes;
using LiPictureCloud.Desktop.Core.Config;

namespace LiPictureCloud.Desktop.Core.Shell;

public sealed class SingleInstance : IDisposable
{
    private readonly Mutex marker;
    private readonly string name;
    private readonly CancellationTokenSource stop = new();
    private Task? listener;

    private SingleInstance(string name, Mutex marker) => (this.name, this.marker) = (name, marker);

    // Named pipes are machine-wide, unlike the session-local mutex.
    public static string NameFor(SiteKey site, int sessionId) => $"LiPictureCloud.Desktop.{site}.{sessionId}";

    public static SingleInstance? TryAcquire(string name)
    {
        // The handle's lifetime is the lock. Async callers can dispose on a different thread.
        var marker = new Mutex(false, $@"Local\{name}", out var created);
        if (created) return new(name, marker);
        marker.Dispose();
        return null;
    }

    public static void SignalExisting(string name)
    {
        using var pipe = new NamedPipeClientStream(".", name, PipeDirection.Out, PipeOptions.CurrentUserOnly);
        pipe.Connect(2000);
        pipe.WriteByte(1);
    }

    public void Listen(Action activate)
    {
        if (listener != null) throw new InvalidOperationException();
        listener = Task.Run(() => ListenAsync(activate, stop.Token));
    }

    private async Task ListenAsync(Action activate, CancellationToken token)
    {
        using var pipe = new NamedPipeServerStream(name, PipeDirection.In, 1,
            PipeTransmissionMode.Byte, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
        byte[] signal = new byte[1];
        while (!token.IsCancellationRequested)
        {
            await pipe.WaitForConnectionAsync(token);
            try
            {
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
                timeout.CancelAfter(TimeSpan.FromSeconds(2));
                if (await pipe.ReadAsync(signal, timeout.Token) == 1 && signal[0] == 1)
                {
                    // Activation can close the app and synchronously dispose this listener.
                    ThreadPool.QueueUserWorkItem(_ => activate());
                }
            }
            catch (OperationCanceledException) when (!token.IsCancellationRequested) { }
            catch (IOException) { /* Client exited before sending the signal. */ }
            finally { pipe.Disconnect(); }
        }
    }

    public void Dispose()
    {
        stop.Cancel();
        try { listener?.GetAwaiter().GetResult(); }
        catch (OperationCanceledException) { }
        finally
        {
            stop.Dispose();
            marker.Dispose();
        }
    }
}
