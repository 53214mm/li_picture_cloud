using System.Drawing;
using LiPictureCloud.Desktop.Core.Shell;

namespace LiPictureCloud.Desktop.Core.Tests.Shell;

public class IconPickerTests
{
    private static Stream OpenAppIcon() =>
        typeof(IconPickerTests).Assembly.GetManifestResourceStream("app.ico")!;

    [Theory]
    [InlineData(16)]
    [InlineData(24)]
    [InlineData(32)]
    public void PicksExactSizeFromAppIco(int px)
    {
        using var stream = OpenAppIcon();
        var size = new Size(px, px);
        using var icon = IconPicker.Load(stream, size);
        Assert.Equal(size, icon.Size);
    }

    [Fact]
    public void FallsBackToNearestSize()
    {
        using var stream = OpenAppIcon();
        using var icon = IconPicker.Load(stream, new Size(18, 18));
        Assert.NotNull(icon);
        Assert.InRange(icon.Width, 16, 20);
        Assert.Equal(icon.Width, icon.Height);
    }
}
