using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using LiPictureCloud.Desktop.Core.Ingest;

namespace LiPictureCloud.Desktop.Core.Tests.Ingest;

[Trait("Category", "Windows")]
public class ImagePreparerTests : TempFolder
{
    private string Make(int width, int height, Action<Bitmap>? draw = null)
    {
        string file = Path.Combine(Root, "test.png");
        using var bitmap = new Bitmap(width, height);
        draw?.Invoke(bitmap);
        bitmap.Save(file, ImageFormat.Png);
        return file;
    }

    private static async Task<PreparedImage> Prepare(string path) =>
        await new ImagePreparer().PrepareAsync(path, await FileHasher.HashAsync(path));

    [Fact] public async Task TallImageKeepsAspectRatio()
    {
        var result = await Prepare(Make(1080, 4000));
        using var jpeg = new Bitmap(new MemoryStream(result.Jpeg));
        Assert.Equal(new Size(432, 1600), jpeg.Size);
        Assert.Equal((1080, 4000), (result.Width, result.Height));
    }

    [Fact] public async Task SmallImageIsNotUpscaled()
    {
        using var jpeg = new Bitmap(new MemoryStream((await Prepare(Make(800, 600))).Jpeg));
        Assert.Equal(new Size(800, 600), jpeg.Size);
    }

    [Fact] public async Task OutputIsJpeg() =>
        Assert.Equal(new byte[] { 255, 216 }, (await Prepare(Make(100, 100))).Jpeg[..2]);

    [Fact] public async Task TransparentPngBecomesWhite()
    {
        using var jpeg = new Bitmap(new MemoryStream((await Prepare(Make(100, 100))).Jpeg));
        Assert.True(jpeg.GetPixel(0, 0).GetBrightness() > .97f);
    }

    [Fact] public async Task RecognizesChineseAndLatinText()
    {
        var path = Make(1200, 200, b =>
        {
            using var g = Graphics.FromImage(b);
            using var font = new Font("Microsoft YaHei", 42);
            g.Clear(Color.White);
            g.DrawString("紫藤折纸调度法 ABC-123", font, Brushes.Black, 20, 30);
        });
        var text = (await Prepare(path)).OcrText.Replace(" ", "");
        Assert.Contains("紫藤折纸", text);
        Assert.Contains("ABC", text);
    }

    [Fact] public async Task CorruptFileIsDecodeError() =>
        Assert.Equal("DECODE_ERROR", (await Assert.ThrowsAsync<PreparationException>(() => Prepare(FileAt("bad.jpg")))).Code);

    [Fact] public async Task ChangedContentIsDetected() =>
        Assert.Equal("CHANGED", (await Assert.ThrowsAsync<PreparationException>(() =>
            new ImagePreparer().PrepareAsync(FileAt("changed.jpg"), "wrong"))).Code);

    [Fact] public async Task NoisyHugeImageFallsBackUnderLimit()
    {
        var path = Make(4000, 4000, image =>
        {
            var data = image.LockBits(new Rectangle(0, 0, 4000, 4000), ImageLockMode.WriteOnly, PixelFormat.Format32bppArgb);
            var random = new Random(1);
            var row = new byte[data.Stride];
            for (int y = 0; y < 4000; y++)
            {
                random.NextBytes(row);
                for (int x = 0; x < row.Length; x += 4) { row[x] = row[x + 1] = row[x + 2]; row[x + 3] = 255; }
                Marshal.Copy(row, 0, data.Scan0 + y * data.Stride, row.Length);
            }
            image.UnlockBits(data);
        });
        Assert.True(new FileInfo(path).Length < ImageFiles.MaxSize);
        try { Assert.InRange((await Prepare(path)).Jpeg.Length, 2, ImagePreparer.MaxUploadJpegBytes); }
        catch (PreparationException e) { Assert.Equal("TOO_LARGE", e.Code); }
    }
}
