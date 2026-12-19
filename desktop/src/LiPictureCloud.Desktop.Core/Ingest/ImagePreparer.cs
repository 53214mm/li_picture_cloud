using System.Security.Cryptography;
using System.Text.RegularExpressions;
using Windows.Globalization;
using Windows.Graphics.Imaging;
using Windows.Media.Ocr;

namespace LiPictureCloud.Desktop.Core.Ingest;

public sealed record PreparedImage(byte[] Jpeg, int Width, int Height, string OcrText)
{
    public override string ToString() => "PreparedImage[redacted]";
}

public sealed class PreparationException(string code) : Exception(code)
{
    public string Code { get; } = code;
}

public interface IImagePreparer
{
    Task<PreparedImage> PrepareAsync(string path, string expectedHash, CancellationToken token = default);
}

public sealed class ImagePreparer : IImagePreparer
{
    public const int MaxUploadJpegBytes = (int)(1.4 * 1024 * 1024);
    private static readonly Lazy<OcrEngine?> Engine = new(() =>
        OcrEngine.TryCreateFromLanguage(new Language("zh-Hans-CN")));
    private static readonly SemaphoreSlim OcrSlot = new(1);

    public async Task<PreparedImage> PrepareAsync(string path, string expectedHash, CancellationToken token = default)
    {
        byte[] bytes;
        using (var file = FileHasher.Open(path))
        {
            long length = file.Length;
            if (length > ImageFiles.MaxSize) throw new PreparationException("TOO_LARGE");
            bytes = new byte[length];
            if (await file.ReadAtLeastAsync(bytes, bytes.Length, false, token) != length || file.Length != length)
                throw new PreparationException("CHANGED");
        }
        if (Convert.ToHexStringLower(SHA256.HashData(bytes)) != expectedHash)
            throw new PreparationException("CHANGED");

        var engine = Engine.Value ?? throw new PreparationException("OCR_UNAVAILABLE");
        try
        {
            using var stream = new MemoryStream(bytes, writable: false).AsRandomAccessStream();
            var decoder = await BitmapDecoder.CreateAsync(stream).AsTask(token);
            var width = checked((int)decoder.PixelWidth);
            var height = checked((int)decoder.PixelHeight);
            string text = await ReadTextAsync(decoder, engine, token);
            var jpeg = await ImageCodec.EncodeAsync(decoder, 1600, .88f, token);
            if (jpeg.Length > MaxUploadJpegBytes) jpeg = await ImageCodec.EncodeAsync(decoder, 1600, .75f, token);
            if (jpeg.Length > MaxUploadJpegBytes) jpeg = await ImageCodec.EncodeAsync(decoder, 1280, .75f, token);
            if (jpeg.Length > MaxUploadJpegBytes) throw new PreparationException("TOO_LARGE");
            return new(jpeg, width, height, text);
        }
        catch (Exception ex) when (ex is not (OperationCanceledException or PreparationException or OutOfMemoryException))
        {
            throw new PreparationException("DECODE_ERROR");
        }
    }

    private static async Task<string> ReadTextAsync(BitmapDecoder decoder, OcrEngine engine, CancellationToken token)
    {
        await OcrSlot.WaitAsync(token);
        try
        {
            using var bitmap = Math.Max(decoder.PixelWidth, decoder.PixelHeight) <= OcrEngine.MaxImageDimension
                ? await decoder.GetSoftwareBitmapAsync().AsTask(token)
                : await decoder.GetSoftwareBitmapAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore,
                    ImageCodec.Scale(decoder, OcrEngine.MaxImageDimension), ExifOrientationMode.IgnoreExifOrientation,
                    ColorManagementMode.DoNotColorManage).AsTask(token);
            var result = await engine.RecognizeAsync(bitmap).AsTask(token);
            return string.Join("\n", result.Lines.Select(line =>
                Regex.Replace(line.Text, @"(?<=[\u4e00-\u9fff])\s+(?=[\u4e00-\u9fff])", "")));
        }
        finally { OcrSlot.Release(); }
    }
}
