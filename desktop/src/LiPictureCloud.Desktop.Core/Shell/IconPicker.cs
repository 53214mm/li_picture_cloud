using System.Drawing;

namespace LiPictureCloud.Desktop.Core.Shell;

public static class IconPicker
{
    public static Icon Load(Stream ico, Size size) => new(ico, size);
}
