using System.Drawing;
using System.Drawing.Imaging;
using LiPictureCloud.Desktop.Core.Preview;

namespace LiPictureCloud.Desktop.Core.Tests.Preview;

public class ThumbnailMakerTests
{
    private static async Task<Bitmap> Decode(byte[] bytes)
    {
        var jpeg = await new ThumbnailMaker().MakeAsync(bytes,default);
        Assert.Equal(new byte[]{255,216},jpeg[..2]);
        using var stream = new MemoryStream(jpeg);
        using var decoded = new Bitmap(stream);
        return new Bitmap(decoded);
    }

    [Theory]
    [InlineData(400,1600,320,1280)]
    [InlineData(3840,1080,640,180)]
    [InlineData(300,200,300,200)]
    public async Task KeepsRatioWithoutUpscalingOrCropping(int width,int height,int expectedWidth,int expectedHeight)
    {
        using var bitmap = new Bitmap(width,height);
        using var g = Graphics.FromImage(bitmap);
        g.Clear(Color.White);
        foreach (int x in new[] { 0,width-70 })
            foreach (int y in new[] { 0,height-70 }) g.FillRectangle(Brushes.Black,x,y,70,70);
        using var stream = new MemoryStream();
        bitmap.Save(stream,ImageFormat.Png);
        using var thumb = await Decode(stream.ToArray());
        Assert.Equal(new Size(expectedWidth,expectedHeight),thumb.Size);
        foreach (int x in new[] { 0,thumb.Width-1 })
            foreach (int y in new[] { 0,thumb.Height-1 }) Assert.True(thumb.GetPixel(x,y).GetBrightness()<.1f);
    }

    [Fact] public async Task TransparentPngGetsWhiteBackground()
    {
        using var thumb = await Decode(LocalImageChannelTests.Picture(ImageFormat.Png));
        foreach (int x in new[] { 0,thumb.Width-1 })
            foreach (int y in new[] { 0,thumb.Height-1 }) Assert.True(thumb.GetPixel(x,y).GetBrightness()>.97f);
    }

    [Fact] public async Task HonorsExifOrientationBeforeFitting()
    {
        byte[] jpeg = LocalImageChannelTests.Picture(ImageFormat.Jpeg,1600,400);
        byte[] rotate = Convert.FromHexString("FFE1002245786966000049492A0008000000010012010300010000000600000000000000");
        using var result = await Decode([..jpeg[..2],..rotate,..jpeg[2..]]);
        Assert.Equal(new Size(320,1280),result.Size);
    }

    [Fact] public async Task CorruptImageThrowsDecodeError() =>
        await Assert.ThrowsAsync<InvalidDataException>(()=>new ThumbnailMaker().MakeAsync([1,2,3],default));
}
