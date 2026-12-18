using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32.SafeHandles;

namespace Ruve.Media;

// Standalone, no UNO, no process launcher. Captions never leave this file.
sealed class NativeImpress : IPresentationProvider
{
    readonly ImpressDispatchLease<Target> lease=new();
    readonly Dictionary<string,(long Stamp,long Bytes,bool Trusted)> trust=new(StringComparer.OrdinalIgnoreCase);
    readonly record struct Target(nint Window,uint Pid,uint Thread,long Birth,string File,string CaptionFingerprint,nint Monitor);
    public bool Supported=>true;
    public bool IsImpressForeground(){
        nint hwnd=Native.GetForegroundWindow();
        if(hwnd==0)return false;
        return ProcessFor(hwnd,out _,out _,out _,out string file)&&Path.GetFileName(file).Equals("soffice.bin",StringComparison.OrdinalIgnoreCase);
    }
    public PresentationProbe Probe(){
        var target=Capture();
        var id=lease.Observe(target,Environment.TickCount64);
        return id is null?new("unavailable","libreoffice"):
            new("ready","libreoffice",id,true,true);
    }
    public void Forget()=>lease.Observe(null,Environment.TickCount64);
    public bool TryMove(string identity,string action,Func<bool> allowed){
        uint key=ImpressWindowPolicy.Key(action);
        if(key==0||!allowed()||!NoModifiers()||Capture() is not { } current)return false;
        if(!lease.Consume(identity,current,key,Environment.TickCount64))return false;
        uint scan=Native.MapVirtualKeyW(key,4);
        if((scan&255)==0||!allowed()||!NoModifiers()||Capture()!=current||!QuickExact(current))return false;
        uint down=1|(scan&255)<<16|0x01000000;
        const uint flags=0x0001|0x0002|0x0020; // BLOCK|ABORTIFHUNG|ERRORONEXIT; never broadcast.
        if(Native.SendMessageTimeoutW(current.Window,0x0100,key,(nint)down,flags,180,out _)==0)return false;
        if(allowed()&&NoModifiers()&&Capture()==current&&QuickExact(current))
            _=Native.SendMessageTimeoutW(current.Window,0x0101,key,(nint)(down|0xC0000000),flags,120,out _);
        return true; // dispatch, not a claim to know slide index/animation or an app-level acknowledgement
    }
    static bool QuickExact(Target observed)=>Native.GetForegroundWindow()==observed.Window&&
        Native.GetWindowThreadProcessId(observed.Window,out uint pid)==observed.Thread&&pid==observed.Pid;
    Target? Capture(){
        nint hwnd=Native.GetForegroundWindow();
        if(hwnd==0||hwnd==0xffff||!Native.IsWindowVisible(hwnd)||!Native.IsWindowEnabled(hwnd)||Native.IsIconic(hwnd)||
            Native.GetAncestor(hwnd,2)!=hwnd)return null;
        var type=new StringBuilder(64);
        if(Native.GetClassNameW(hwnd,type,type.Capacity)==0||type.ToString()!="SALTMPSUBFRAME")return null;
        var title=new StringBuilder(1024);
        if(Native.GetWindowTextW(hwnd,title,title.Capacity)<=0||title.Length>=title.Capacity-1)return null;
        uint style=unchecked((uint)Native.GetWindowLongW(hwnd,-16));
        var fullscreen=(style&0x40C00000)==0?FullscreenMonitor(hwnd):0; // no child/caption style
        if(fullscreen==0||!ProcessFor(hwnd,out uint pid,out uint thread,out long birth,out string file))return null;
        var gui=new Native.GuiInfo{Size=(uint)Marshal.SizeOf<Native.GuiInfo>()};
        if(!Native.GetGUIThreadInfo(thread,ref gui)||gui.Active!=hwnd||gui.Focus==0||
            (gui.Focus!=hwnd&&(!Native.IsChild(hwnd,gui.Focus)||Native.GetWindowThreadProcessId(gui.Focus,out uint focusPid)!=thread||focusPid!=pid))||
             gui.Capture!=0||gui.Menu!=0||gui.Caret!=0||(gui.Flags&0x1e)!=0)return null;
        if(!ImpressWindowPolicy.Slideshow(true,true,true,true,true,true,type.ToString(),title.ToString())||!TrustedLo(file))return null;
        // Store only a process-local hash as part of exact HWND/PID/thread/birth/path/focus identity.
        string captionFingerprint=Convert.ToHexString(SHA256.HashData(Encoding.Unicode.GetBytes(title.ToString())));
        if(Native.GetForegroundWindow()!=hwnd)return null;
        return new(hwnd,pid,thread,birth,file,captionFingerprint,fullscreen);
    }
    bool TrustedLo(string path){
        try{
            if(path.Length<4||!char.IsAsciiLetter(path[0])||path[1]!=':'||path[2]!=Path.DirectorySeparatorChar||
                path.IndexOf(':',2)>=0||!Path.GetFileName(path).Equals("soffice.bin",StringComparison.OrdinalIgnoreCase)||
                !string.Equals(Path.GetFullPath(path),path,StringComparison.OrdinalIgnoreCase)||
                new DriveInfo(Path.GetPathRoot(path)!).DriveType is not(DriveType.Fixed or DriveType.Removable))return false;
            for(string? item=path;item is not null;item=Path.GetDirectoryName(item))
                if((File.GetAttributes(item)&(FileAttributes.ReparsePoint|FileAttributes.Offline|FileAttributes.Device))!=0)return false;
            var bin=new FileInfo(path);
            if(!bin.Exists||bin.Length is <512 or >100_000_000)return false;
            long stamp=bin.LastWriteTimeUtc.Ticks,bytes=bin.Length;
            if(trust.TryGetValue(path,out var cached)&&cached.Stamp==stamp&&cached.Bytes==bytes)return cached.Trusted;
            bool signed=false;
            using var hold=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read);
            if(PowerPointRemote.Trust(path)){
#pragma warning disable SYSLIB0057
                using var certificate=X509Certificate.CreateFromSignedFile(path);
#pragma warning restore SYSLIB0057
                signed=Regex.IsMatch(certificate.Subject,@"(^|,\s*)O\s*=\s*The Document Foundation(,|$)",
                    RegexOptions.IgnoreCase|RegexOptions.CultureInvariant);
            }
            if(trust.Count>=8)trust.Clear();
            trust[path]=(stamp,bytes,signed);return signed;
        }catch(Exception e)when(e is IOException or ArgumentException or UnauthorizedAccessException or
            CryptographicException or System.Security.SecurityException or NotSupportedException){return false;}
    }
    static bool ProcessFor(nint hwnd,out uint pid,out uint thread,out long birth,out string path){
        birth=0;path="";
        thread=Native.GetWindowThreadProcessId(hwnd,out pid);
        if(thread==0||pid==0)return false;
        using var process=Native.OpenProcess(0x1000,false,pid);
        if(process.IsInvalid)return false;
        var filename=new StringBuilder(1024);uint size=(uint)filename.Capacity;
        if(!Native.QueryFullProcessImageNameW(process,0,filename,ref size)||
            !Native.GetProcessTimes(process,out birth,out _,out _,out _))return false;
        path=filename.ToString();return path.Length>0;
    }
    static nint FullscreenMonitor(nint window){
        if(!Native.GetWindowRect(window,out var bounds))return 0;
        nint monitor=Native.MonitorFromWindow(window,0);
        var info=new Native.MonitorInfo{Size=(uint)Marshal.SizeOf<Native.MonitorInfo>()};
        if(monitor==0||!Native.GetMonitorInfoW(monitor,ref info))return 0;
        const int edge=8;
        return Math.Abs(bounds.Left-info.Bounds.Left)<=edge&&Math.Abs(bounds.Top-info.Bounds.Top)<=edge&&
            Math.Abs(bounds.Right-info.Bounds.Right)<=edge&&Math.Abs(bounds.Bottom-info.Bounds.Bottom)<=edge?monitor:0;
    }
    static bool NoModifiers(){
        foreach(int vk in new[]{0x10,0x11,0x12,0x5b,0x5c})
            if((Native.GetAsyncKeyState(vk)&0x8000)!=0)return false;
        return true;
    }
    static class Native{
        [StructLayout(LayoutKind.Sequential)]internal struct Rect{public int Left,Top,Right,Bottom;}
        [StructLayout(LayoutKind.Sequential)]internal struct MonitorInfo{public uint Size;public Rect Bounds,Work;public uint Flags;}
        [StructLayout(LayoutKind.Sequential)]internal struct GuiInfo{
            public uint Size,Flags;public nint Active,Focus,Capture,Menu,MoveSize,Caret;public Rect CaretBounds;
        }
        [DllImport("user32.dll")]internal static extern nint GetForegroundWindow();
        [DllImport("user32.dll")]internal static extern bool IsWindowVisible(nint hwnd);
        [DllImport("user32.dll")]internal static extern bool IsWindowEnabled(nint hwnd);
        [DllImport("user32.dll")]internal static extern bool IsIconic(nint hwnd);
        [DllImport("user32.dll")]internal static extern nint GetAncestor(nint hwnd,uint flag);
        [DllImport("user32.dll")]internal static extern bool IsChild(nint parent,nint child);
        [DllImport("user32.dll")]internal static extern uint GetWindowThreadProcessId(nint hwnd,out uint pid);
        [DllImport("user32.dll")]internal static extern bool GetGUIThreadInfo(uint thread,ref GuiInfo gui);
        [DllImport("user32.dll",CharSet=CharSet.Unicode)]internal static extern int GetClassNameW(nint hwnd,StringBuilder value,int capacity);
        [DllImport("user32.dll",CharSet=CharSet.Unicode)]internal static extern int GetWindowTextW(nint hwnd,StringBuilder value,int capacity);
        [DllImport("user32.dll",CharSet=CharSet.Unicode)]internal static extern int GetWindowLongW(nint hwnd,int index);
        [DllImport("user32.dll")]internal static extern bool GetWindowRect(nint hwnd,out Rect rectangle);
        [DllImport("user32.dll")]internal static extern nint MonitorFromWindow(nint hwnd,uint flags);
        [DllImport("user32.dll",CharSet=CharSet.Unicode)]internal static extern bool GetMonitorInfoW(nint monitor,ref MonitorInfo info);
        [DllImport("user32.dll")]internal static extern short GetAsyncKeyState(int vk);
        [DllImport("user32.dll",CharSet=CharSet.Unicode)]internal static extern uint MapVirtualKeyW(uint code,uint kind);
        [DllImport("user32.dll",CharSet=CharSet.Unicode)]internal static extern nint SendMessageTimeoutW(nint hwnd,uint msg,nuint key,nint details,uint flags,uint time,out nuint response);
        [DllImport("kernel32.dll")]internal static extern SafeProcessHandle OpenProcess(uint permission,bool inherit,uint pid);
        [DllImport("kernel32.dll",CharSet=CharSet.Unicode)]internal static extern bool QueryFullProcessImageNameW(SafeProcessHandle process,uint flags,StringBuilder path,ref uint size);
        [DllImport("kernel32.dll")]internal static extern bool GetProcessTimes(SafeProcessHandle process,out long creation,out long exit,out long kernel,out long user);
    }
}

sealed class PresentationProviders(IPresentationProvider powerpoint) : IPresentationProvider
{
    readonly NativeImpress impress=new();
    public bool Supported=>powerpoint.Supported||impress.Supported;
    public PresentationProbe Probe(){
        if(impress.IsImpressForeground())return impress.Probe();
        impress.Forget();return powerpoint.Probe();
    }
    public bool TryMove(string identity,string command,Func<bool> permit)=>
        identity.StartsWith("impress:",StringComparison.Ordinal)?impress.TryMove(identity,command,permit):powerpoint.TryMove(identity,command,permit);
}

