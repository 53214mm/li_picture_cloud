using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace LiPictureCloud.Desktop.Core.Ingest;

internal static class ImageCodec
{
    internal static BitmapTransform Scale(BitmapDecoder decoder, uint limit)
    {
        double factor = Math.Min(1, (double)limit / Math.Max(decoder.PixelWidth, decoder.PixelHeight));
        return new()
        {
            ScaledWidth = Math.Max(1, (uint)Math.Round(decoder.PixelWidth * factor)),
            ScaledHeight = Math.Max(1, (uint)Math.Round(decoder.PixelHeight * factor)),
            InterpolationMode = BitmapInterpolationMode.Fant
        };
    }

    internal static async Task<byte[]> EncodeAsync(BitmapDecoder decoder, uint limit, float quality, CancellationToken token)
    {
        return await JpegAsync(decoder,Scale(decoder,limit),quality,ExifOrientationMode.IgnoreExifOrientation,false,token);
    }

    internal static async Task<byte[]> JpegAsync(BitmapDecoder decoder, BitmapTransform scale, float quality,
        ExifOrientationMode orientation, bool swap, CancellationToken token)
    {
        var data = await decoder.GetPixelDataAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied, scale,
            orientation, ColorManagementMode.DoNotColorManage).AsTask(token);
        var pixels = data.DetachPixelData();
        for (int i = 0; i < pixels.Length; i += 4)
        {
            int white = 255 - pixels[i + 3];
            for (int j = i; j < i + 3; j++) pixels[j] = (byte)Math.Min(255, pixels[j] + white);
            pixels[i + 3] = 255;
        }
        using var output = new InMemoryRandomAccessStream();
        var options = new BitmapPropertySet
        {
            { "ImageQuality", new BitmapTypedValue(quality, Windows.Foundation.PropertyType.Single) }
        };
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.JpegEncoderId, output, options).AsTask(token);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, swap ? scale.ScaledHeight : scale.ScaledWidth,
            swap ? scale.ScaledWidth : scale.ScaledHeight,
            96, 96, pixels);
        await encoder.FlushAsync().AsTask(token);
        var jpeg = new byte[output.Size];
        using var reader = new DataReader(output.GetInputStreamAt(0));
        await reader.LoadAsync((uint)jpeg.Length).AsTask(token);
        reader.ReadBytes(jpeg);
        return jpeg;
    }
}
