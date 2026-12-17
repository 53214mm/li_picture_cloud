using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace LiPictureCloud.Desktop.Core.Preview;

internal static class PreviewCodec
{
    private static readonly SemaphoreSlim TiffSlot = new(1);

    internal static async Task<ChannelResponse> OriginalAsync(byte[] bytes,CancellationToken token)
    {
        using var input = new MemoryStream(bytes,false).AsRandomAccessStream();
        var decoder = await BitmapDecoder.CreateAsync(input).AsTask(token);
        var type = decoder.DecoderInformation.MimeTypes.First();
        if (type is "image/png" or "image/jpeg" or "image/bmp" or "image/gif" or "image/webp")
            return new(200,type,bytes);
        if (type != "image/tiff") return ChannelResponse.Missing;
        await TiffSlot.WaitAsync(token);
        try
        {
            LimitPixels(decoder);
            double scale = Math.Min(1,8192d/Math.Max(decoder.PixelWidth,decoder.PixelHeight));
            var transform = new BitmapTransform {
                ScaledWidth = Math.Max(1,(uint)Math.Round(decoder.PixelWidth*scale)),
                ScaledHeight = Math.Max(1,(uint)Math.Round(decoder.PixelHeight*scale))
            };
            using var pixels = await decoder.GetSoftwareBitmapAsync(BitmapPixelFormat.Bgra8,BitmapAlphaMode.Premultiplied,
                transform,ExifOrientationMode.RespectExifOrientation,ColorManagementMode.DoNotColorManage).AsTask(token);
            using var output = new InMemoryRandomAccessStream();
            var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId,output).AsTask(token);
            encoder.SetSoftwareBitmap(pixels);
            await encoder.FlushAsync().AsTask(token);
            if (output.Size > (ulong)Ingest.ImageFiles.MaxSize) return ChannelResponse.Missing;
            var result = new byte[output.Size];
            await output.AsStreamForRead().ReadExactlyAsync(result,token);
            return new(200,"image/png",result);
        }
        finally { TiffSlot.Release(); }
    }

    internal static void LimitPixels(BitmapDecoder decoder)
    {
        if ((ulong)decoder.PixelWidth*decoder.PixelHeight > 32_000_000) throw new InvalidDataException();
    }
}
