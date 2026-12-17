using LiPictureCloud.Desktop.Core.Ingest;
using Windows.Graphics.Imaging;

namespace LiPictureCloud.Desktop.Core.Preview;

public sealed class ThumbnailMaker : IThumbnailMaker
{
    public async Task<byte[]> MakeAsync(byte[] source,CancellationToken token)
    {
        try
        {
            using var input = new MemoryStream(source,false).AsRandomAccessStream();
            var decoder = await BitmapDecoder.CreateAsync(input).AsTask(token);
            PreviewCodec.LimitPixels(decoder);
            // WIC scales in encoded axes, then applies the stored rotation.
            bool swap = decoder.PixelWidth != decoder.OrientedPixelWidth;
            double ratio = Math.Min(1,Math.Min(640d/decoder.OrientedPixelWidth,1280d/decoder.OrientedPixelHeight));
            var scale = new BitmapTransform
            {
                ScaledWidth = Math.Max(1,(uint)Math.Round(decoder.PixelWidth*ratio)),
                ScaledHeight = Math.Max(1,(uint)Math.Round(decoder.PixelHeight*ratio)),
                InterpolationMode = BitmapInterpolationMode.Fant
            };
            return await ImageCodec.JpegAsync(decoder,scale,.8f,ExifOrientationMode.RespectExifOrientation,swap,token);
        }
        catch (Exception e) when (e is not (OperationCanceledException or OutOfMemoryException or InvalidDataException))
        { throw new InvalidDataException(); }
    }
}
