using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Security.Cryptography;

namespace Ruve.Media;

internal sealed class DesktopWallpaper(Func<string?>? currentPath=null):IWallpaperSource
{
    const long InputMax=40*1024*1024;
    const int MaxSide=720;
    readonly object gate=new();
    readonly Func<string?> source=currentPath??CurrentPath;
    Task<Artwork?>? active;
    Artwork? cache;
    (string,long,long)? stamp;
    long checkedAt,generation;

    public Task<Artwork?> Read()
    {
        lock(gate){
            if(active is {IsCompleted:false})return active;
            long now=Environment.TickCount64;
            if(checkedAt!=0&&now-checkedAt<3000)return Task.FromResult(cache);
            long revision=generation;
            return active=Task.Run(()=>Refresh(revision));
        }
    }

    public void Clear()
    {
        lock(gate){generation++;cache=null;stamp=null;checkedAt=0;active=null;}
    }

    Artwork? Refresh(long revision)
    {
        Artwork? next=null;
        (string,long,long)? key=null;
        try{
            string? path=source();
            if(path is not null&&IsLocalFile(path)){
                var file=new FileInfo(path);
                if(file is { Exists:true,Length:>0 and <=InputMax }){
                    key=(path,file.Length,file.LastWriteTimeUtc.Ticks);
                    lock(gate){
                        if(revision!=generation)return null;
                        if(stamp==key){checkedAt=Environment.TickCount64;return cache;}
                    }
                    using var input=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read|FileShare.Delete);
                    if(input.Length is >0 and <=InputMax)next=Encode(input);
                }
            }
        }catch(Exception ex) when(ex is IOException or UnauthorizedAccessException or ArgumentException or ExternalException or
           OutOfMemoryException or NotSupportedException or System.Security.SecurityException){}
        lock(gate){
            if(revision!=generation)return null;
            stamp=key;cache=next;checkedAt=Environment.TickCount64;return next;
        }
    }

    static bool IsLocalFile(string path)
    {
        if(path.Length<4||!char.IsAsciiLetter(path[0])||path[1]!=':'||path[2]!='\\'||path.IndexOf(':',2)>=0||
           !string.Equals(Path.GetFullPath(path),path,StringComparison.OrdinalIgnoreCase)||
           new DriveInfo(Path.GetPathRoot(path)!).DriveType!=DriveType.Fixed)return false;
        // Do not resolve filesystem links, UNC locations, cloud placeholders, or remote files.
        for(string? item=path;item is not null;item=Path.GetDirectoryName(item))
            if((File.GetAttributes(item)&(FileAttributes.ReparsePoint|FileAttributes.Offline|FileAttributes.Device))!=0)return false;
        return true;
    }

    static Artwork? Encode(Stream input)
    {
        Span<byte> signature=stackalloc byte[8];
        if(input.ReadAtLeast(signature,signature.Length,false)!=signature.Length)return null;
        if(!(signature[0]==0xff&&signature[1]==0xd8&&signature[2]==0xff||
             signature.SequenceEqual(new byte[]{137,80,78,71,13,10,26,10})||
             signature[0]==66&&signature[1]==77))return null;
        input.Position=0;
        using var source=Image.FromStream(input,useEmbeddedColorManagement:false,validateImageData:true);
        if(source.Width<1||source.Height<1||source.Width>12000||source.Height>12000||
            (long)source.Width*source.Height>40_000_000)return null;
        var codec=ImageCodecInfo.GetImageEncoders().Single(x=>x.FormatID==ImageFormat.Jpeg.Guid);
        foreach(var (limit,quality) in new (int,long)[]{(MaxSide,60),(MaxSide,47),(540,45),(360,42)}){
            double scale=Math.Min(1d,(double)limit/Math.Max(source.Width,source.Height));
            using var output=new Bitmap(Math.Max(1,(int)Math.Round(source.Width*scale)),
                Math.Max(1,(int)Math.Round(source.Height*scale)),PixelFormat.Format24bppRgb);
            using(var canvas=Graphics.FromImage(output)){
                canvas.Clear(Color.Black);
                canvas.InterpolationMode=InterpolationMode.HighQualityBicubic;
                canvas.DrawImage(source,0,0,output.Width,output.Height);
            }
            // Pixel-only copy to a new bitmap; do not copy EXIF/IPTC/XMP or original bytes.
            using var bytes=new MemoryStream();
            using var options=new EncoderParameters(1);
            options.Param[0]=new EncoderParameter(System.Drawing.Imaging.Encoder.Quality,quality);
            output.Save(bytes,codec,options);
            if(bytes.Length is >0 and <=RemoteServer.WallpaperMaxBytes){
                var encoded=bytes.ToArray();
                return new(Convert.ToHexString(SHA256.HashData(encoded)),encoded);
            }
        }
        return null;
    }

    static string? CurrentPath()
    {
        var type=Type.GetTypeFromCLSID(new Guid("C2CF3110-460E-4FC1-B9D0-8A1C0C9CC4BD"),true)!;
        var host=(IDesktopWallpaper)Activator.CreateInstance(type)!;
        try{
            if(host.GetMonitorDevicePathCount(out var count)!=0)return null;
            for(uint index=0;index<Math.Min(count,64);index++){
                if(host.GetMonitorDevicePathAt(index,out string monitor)!=0||string.IsNullOrEmpty(monitor)||
                   host.GetMonitorRECT(monitor,out var rect)!=0||rect.Left!=0||rect.Top!=0)continue;
                return host.GetWallpaper(monitor,out string wallpaper)==0&&!string.IsNullOrWhiteSpace(wallpaper)?wallpaper:null;
            }
            return null;
        }finally{Marshal.FinalReleaseComObject(host);}
    }

    [StructLayout(LayoutKind.Sequential)]
    struct Rect{public int Left,Top,Right,Bottom;}
    [ComImport,Guid("B92B56A9-8B55-4E14-9A89-0199BBB6F93B"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IDesktopWallpaper
    {
        [PreserveSig] int SetWallpaper([MarshalAs(UnmanagedType.LPWStr)]string monitor,[MarshalAs(UnmanagedType.LPWStr)]string wallpaper);
        [PreserveSig] int GetWallpaper([MarshalAs(UnmanagedType.LPWStr)]string monitor,[MarshalAs(UnmanagedType.LPWStr)]out string wallpaper);
        [PreserveSig] int GetMonitorDevicePathAt(uint index,[MarshalAs(UnmanagedType.LPWStr)]out string path);
        [PreserveSig] int GetMonitorDevicePathCount(out uint count);
        [PreserveSig] int GetMonitorRECT([MarshalAs(UnmanagedType.LPWStr)]string monitor,out Rect rect);
    }
}
