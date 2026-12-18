using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32;

namespace Ruve.Media;

// Never starts PowerPoint or its COM server. Reads verified local foreground/window/ROT
// identity and invokes only PowerPoint's own slideshow methods against that exact view.
sealed class PowerPointRemote:IPresentationProvider
{
    static readonly Guid PowerPointClsid=new("91493441-5A91-11CF-8700-00AA0060263B");
    static readonly Guid TrustAction=new("00AAC56B-CD44-11D0-8CC2-00C04FC295EE");
    readonly Dictionary<string,(long Stamp,long Bytes,bool Valid)> verified=new(StringComparer.OrdinalIgnoreCase);
    static readonly string[] ProgramRoots=new[]{
        Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
        Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86)
    }.Where(p=>!string.IsNullOrWhiteSpace(p)).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
    readonly bool supported=HasPowerPoint();
    public bool Supported=>supported;
    internal Action<string>? FixtureDiagnostic {get;set;}
    void Trace(string stage)=>FixtureDiagnostic?.Invoke(stage);
    readonly record struct Focus(nint Window,uint Pid,uint Thread,long Born,string File);
    static bool HasPowerPoint(){
        foreach(string root in ProgramRoots){
            foreach(string office in new[]{@"Microsoft Office\root\Office16\POWERPNT.EXE",@"Microsoft Office\Office16\POWERPNT.EXE"})
                if(File.Exists(Path.Combine(root,office)))return true;
        }
        try{
            foreach(var slot in new[]{RegistryView.Registry64,RegistryView.Registry32}){
                using var hive=RegistryKey.OpenBaseKey(RegistryHive.LocalMachine,slot);
                using var key=hive.OpenSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\powerpnt.exe");
                if(key?.GetValue(null) is string path&&OfficeLocation(path.Trim('"'))&&File.Exists(path.Trim('"')))return true;
            }
        }catch(Exception e)when(e is UnauthorizedAccessException or System.Security.SecurityException){}
        return false;
    }
    public PresentationProbe Probe()=>Inspect(null,null,null).Status;
    public bool TryMove(string identity,string action,Func<bool> stillAuthorized){
        if(action is not("next" or "previous")||!stillAuthorized())return false;
        return Inspect(identity,action,stillAuthorized).Moved;
    }
    (PresentationProbe Status,bool Moved) Inspect(string? expected,string? action,Func<bool>? permit)
    {
        const string Provider="powerpoint";
        var unavailable=new PresentationProbe("unavailable");
        var opened=new List<object>();
        bool apartment=false;
        try{
            if(!TryFocus(out var initial)){Trace("no-foreground");return (unavailable,false);}
            string product=Path.GetFileName(initial.File);
            if((product.Equals("soffice.bin",StringComparison.OrdinalIgnoreCase)||product.Equals("soffice.exe",StringComparison.OrdinalIgnoreCase))&&InProgramFiles(initial.File))
                return (new("unsupported","libreoffice"),false);
            if(!product.Equals("POWERPNT.EXE",StringComparison.OrdinalIgnoreCase)){
                Trace("not-powerpoint-foreground");return (!supported?new("unsupported"):unavailable,false);
            }
            if(!OfficeLocation(initial.File)){Trace("untrusted-office-location");return (unavailable,false);}
            if(!AuthenticodeMicrosoft(initial.File)||!StillFocused(initial)){Trace("trust-or-focus");return (unavailable,false);}
            Trace("verified-foreground");
            int init=CoInitializeEx(0,0);
            apartment=init>=0;
            if(!apartment&&init!=unchecked((int)0x80010106))return (unavailable,false);
            var clsid=PowerPointClsid;
            int rot=GetActiveObject(in clsid,0,out object? app);
            if(rot!=0||app is null){
                Trace($"rot-{rot:X8}");
                app=FromNativeWindow(initial.Pid,opened);
                if(app is null){Trace("no-native-office-object");return (unavailable,false);}
            }
            opened.Add(app);Trace("office-object");
            object windows=Keep(Get(app,"SlideShowWindows"),opened);
            int count=Number(windows,"Count");
            if(count is <1 or >16){Trace("no-show-window");return (unavailable,false);}
            for(int index=1;index<=count;index++){
                object show=Keep(Get(windows,"Item",index),opened);
                nint hwnd=Handle(show);
                if(hwnd!=initial.Window){Trace("show-not-exact-foreground");continue;}
                int fullscreen=Number(show,"IsFullScreen");
                if(fullscreen is not (-1 or 1)||!StillFocused(initial)||!Fullscreen(hwnd)){Trace("not-fullscreen");return (unavailable,false);}
                Trace("exact-show");
                object view=Keep(Get(show,"View"),opened);
                if(Number(view,"State")!=1){Trace("show-not-running");return (unavailable,false);}
                object deck=Keep(Get(show,"Presentation"),opened);
                object settings=Keep(Get(deck,"SlideShowSettings"),opened);
                int range=Number(settings,"RangeType");
                if(range is not (1 or 2))return (new("unsupported",Provider),false);
                object slides=Keep(Get(deck,"Slides"),opened);
                int total=Number(slides,"Count");
                int from=range==1?1:Number(settings,"StartingSlide"),to=range==1?total:Number(settings,"EndingSlide");
                object current=Keep(Get(view,"Slide"),opened);
                int position=Number(current,"SlideIndex");
                if(from<1||to>total||from>to||position<from||position>to){Trace("invalid-range");return (unavailable,false);}
                bool prev=VisibleNeighbor(slides,position-1,from,-1),next=VisibleNeighbor(slides,position+1,to,1);
                // Win32 HWND identifies the verified show window; PID, thread and process birth
                // fence handle reuse across process instances. Never depend on a COM proxy address.
                string identity=$"{hwnd:X}:{initial.Pid:X}:{initial.Thread:X}:{initial.Born:X}";
                if(!StillFocused(initial)||!Fullscreen(hwnd))return (unavailable,false);
                var ready=new PresentationProbe("ready",Provider,identity,prev,next);
                if(action is null)return (ready,false);
                if(expected!=identity||permit is null||!(action=="next"?next:prev)||!permit()||
                    !StillFocused(initial)||!Fullscreen(hwnd))return (ready,false);
                // Next on the last visible slide can exit a speaker-mode presentation.
                object confirmed=Keep(Get(view,"Slide"),opened);
                if(Number(confirmed,"SlideIndex")!=position||Number(view,"State")!=1||!permit()||!StillFocused(initial))return (ready,false);
                if(action=="next")Call(view,"Next");else Call(view,"Previous");
                return (ready,true);
            }
            return (unavailable,false);
        }catch(Exception e)when(e is ExternalException or TargetInvocationException or InvalidCastException or
            ArgumentException or MissingMemberException or InvalidOperationException or IOException or UnauthorizedAccessException or
            System.Security.SecurityException or System.ComponentModel.Win32Exception){
            // Never serialize COM diagnostics, a file name, a window title, or document content.
            Trace("adapter-error-"+e.GetType().Name+$"-{e.HResult:X8}");
            return (unavailable,false);
        }finally{
            for(int i=opened.Count-1;i>=0;i--)Release(opened[i]);
            if(apartment)CoUninitialize();
        }
    }
    static object? FromNativeWindow(uint expectedProcess,List<object> opened)
    {
        // Office may defer ROT registration until it loses focus. Microsoft documents
        // OBJID_NATIVEOM on a same-process PowerPoint paneClassDC window; this does not
        // start or focus another process. The final action still requires exact show HWND.
        object? result=null;
        int examined=0;
        var nativeDispatch=new Guid("00020400-0000-0000-C000-000000000046");
        bool Candidate(nint hwnd,nint _){
            if(++examined>512)return false;
            GetWindowThreadProcessId(hwnd,out uint pid);
            if(pid!=expectedProcess)return true;
            var klass=new StringBuilder(64);
            if(GetClassNameW(hwnd,klass,klass.Capacity)==0||klass.ToString()!="paneClassDC")return true;
            if(AccessibleObjectFromWindow(hwnd,unchecked((uint)-16),in nativeDispatch,out object? native)!=0||native is null)return true;
            opened.Add(native);
            try{result=Get(native,"Application");}
            catch(Exception e)when(e is COMException or TargetInvocationException or MissingMemberException){return true;}
            return result is null;
        }
        EnumWindows((top,_)=>{
            GetWindowThreadProcessId(top,out uint pid);
            if(pid!=expectedProcess)return true;
            if(!Candidate(top,0))return false;
            EnumChildWindows(top,Candidate,0);
            return result is null&&examined<=512;
        },0);
        return result;
    }
    static bool VisibleNeighbor(object slides,int index,int limit,int step){
        for(int n=0;n<64&&(step>0?index<=limit:index>=limit);n++,index+=step){
            object? slide=null,transition=null;
            try{
                slide=Get(slides,"Item",index);
                transition=Get(slide,"SlideShowTransition");
                if(Number(transition,"Hidden")==0)return true;
            }finally{Release(transition);Release(slide);}
        }
        return false;
    }
    static object Keep(object value,List<object> opened){if(Marshal.IsComObject(value))opened.Add(value);return value;}
    static void Release(object? com){if(com is not null&&Marshal.IsComObject(com))try{Marshal.ReleaseComObject(com);}catch(InvalidComObjectException){}}
    static object Get(object instance,string property,params object[] index)=>instance.GetType().InvokeMember(property,
        BindingFlags.Instance|BindingFlags.Public|BindingFlags.GetProperty,null,instance,index)!;
    static void Call(object instance,string method)=>instance.GetType().InvokeMember(method,
        BindingFlags.Instance|BindingFlags.Public|BindingFlags.InvokeMethod,null,instance,null);
    static int Number(object instance,string name)=>Convert.ToInt32(Get(instance,name),System.Globalization.CultureInfo.InvariantCulture);
    static nint Handle(object show){
        object hwnd;
        try{hwnd=Get(show,"HWND");}
        catch(Exception e)when(e is MissingMemberException or COMException or TargetInvocationException){hwnd=Get(show,"[DISPID=2010]");}
        return hwnd is int i?(nint)(uint)i:(nint)Convert.ToInt64(hwnd,System.Globalization.CultureInfo.InvariantCulture);
    }
    static bool InProgramFiles(string path)=>ProgramRoots.Any(root=>path.StartsWith(Path.TrimEndingDirectorySeparator(root)+"\\",StringComparison.OrdinalIgnoreCase));
    static bool OfficeLocation(string path)=>InProgramFiles(path)&&
        Path.GetFileName(path).Equals("POWERPNT.EXE",StringComparison.OrdinalIgnoreCase)&&
        path.Contains(@"\Microsoft Office\",StringComparison.OrdinalIgnoreCase);
    bool AuthenticodeMicrosoft(string path){
        var local=new FileInfo(path);
        if(!local.Exists||local.Length<1)return false;
        long stamp=local.LastWriteTimeUtc.Ticks,bytes=local.Length;
        if(verified.TryGetValue(path,out var cached)&&cached.Stamp==stamp&&cached.Bytes==bytes)return cached.Valid;
        bool valid=false;
        if(Trust(path)){
#pragma warning disable SYSLIB0057 // Authenticode signer extraction, not loading a loose certificate file.
            using var signer=X509Certificate.CreateFromSignedFile(path);
#pragma warning restore SYSLIB0057
            valid=Regex.IsMatch(signer.Subject,@"(^|,\s*)O\s*=\s*Microsoft Corporation(,|$)",RegexOptions.IgnoreCase|RegexOptions.CultureInvariant);
        }
        verified[path]=(stamp,bytes,valid);
        return valid;
    }
    internal static bool Trust(string path){
        nint name=Marshal.StringToCoTaskMemUni(path);
        nint allocation=Marshal.AllocCoTaskMem(Marshal.SizeOf<TrustFile>());
        try{
            Marshal.StructureToPtr(new TrustFile{Size=(uint)Marshal.SizeOf<TrustFile>(),Name=name},allocation,false);
            var data=new TrustData{Size=(uint)Marshal.SizeOf<TrustData>(),UiChoice=2,UnionChoice=1,File=allocation,
                // Never perform a network lookup or ask UI during a request.
                Flags=0x00001000};
            var action=TrustAction;
            return WinVerifyTrust(new(-1),in action,ref data)==0;
        }finally{Marshal.FreeCoTaskMem(allocation);Marshal.FreeCoTaskMem(name);}
    }
    static bool TryFocus(out Focus f){
        f=default;
        nint hwnd=GetForegroundWindow();
        if(hwnd==0||!IsWindowVisible(hwnd))return false;
        uint thread=GetWindowThreadProcessId(hwnd,out uint pid);
        if(thread==0||pid==0)return false;
        nint process=OpenProcess(0x1000,false,pid);
        if(process==0)return false;
        try{
            var path=new StringBuilder(1024);uint len=(uint)path.Capacity;
            if(!QueryFullProcessImageNameW(process,0,path,ref len)||!GetProcessTimes(process,out long start,out _,out _,out _))return false;
            f=new(hwnd,pid,thread,start,path.ToString());return true;
        }finally{CloseHandle(process);}
    }
    static bool StillFocused(Focus expected)=>TryFocus(out var current)&&current==expected;
    static bool Fullscreen(nint hwnd){
        if(!GetWindowRect(hwnd,out var bounds))return false;
        nint monitor=MonitorFromWindow(hwnd,0);
        var info=new MonitorInfo{Size=(uint)Marshal.SizeOf<MonitorInfo>()};
        if(monitor==0||!GetMonitorInfoW(monitor,ref info))return false;
        const int margin=12;
        return Math.Abs(bounds.Left-info.Screen.Left)<=margin&&Math.Abs(bounds.Top-info.Screen.Top)<=margin&&
            Math.Abs(bounds.Right-info.Screen.Right)<=margin&&Math.Abs(bounds.Bottom-info.Screen.Bottom)<=margin;
    }
    [StructLayout(LayoutKind.Sequential)] struct WinRect{public int Left,Top,Right,Bottom;}
    [StructLayout(LayoutKind.Sequential)] struct MonitorInfo{public uint Size;public WinRect Screen,Work;public uint Flags;}
    [StructLayout(LayoutKind.Sequential)] struct TrustFile{public uint Size;public nint Name,Handle,KnownSubject;}
    [StructLayout(LayoutKind.Sequential)] struct TrustData{
        public uint Size;public nint Policy,Sip;public uint UiChoice,Revocation,UnionChoice;public nint File;
        public uint StateAction;public nint State,Url;public uint Flags,Context;public nint SignatureSettings;
    }
    [DllImport("ole32.dll")] static extern int CoInitializeEx(nint reserved,uint mode);
    [DllImport("ole32.dll")] static extern void CoUninitialize();
    [DllImport("oleaut32.dll")] static extern int GetActiveObject(in Guid clsid,nint reserved,[MarshalAs(UnmanagedType.IUnknown)]out object? result);
    [DllImport("wintrust.dll",ExactSpelling=true)] static extern int WinVerifyTrust(nint window,in Guid action,ref TrustData data);
    delegate bool WindowEnumerator(nint hwnd,nint data);
    [DllImport("oleacc.dll")] static extern int AccessibleObjectFromWindow(nint window,uint id,in Guid interfaceId,[MarshalAs(UnmanagedType.IDispatch)]out object? instance);
    [DllImport("user32.dll")] static extern bool EnumWindows(WindowEnumerator callback,nint data);
    [DllImport("user32.dll")] static extern bool EnumChildWindows(nint hwnd,WindowEnumerator callback,nint data);
    [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern int GetClassNameW(nint hwnd,StringBuilder name,int size);
    [DllImport("user32.dll")] static extern nint GetForegroundWindow();
    [DllImport("user32.dll")] static extern bool IsWindowVisible(nint hwnd);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(nint hwnd,out uint process);
    [DllImport("user32.dll")] static extern bool GetWindowRect(nint hwnd,out WinRect rect);
    [DllImport("user32.dll")] static extern nint MonitorFromWindow(nint hwnd,uint flags);
    [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern bool GetMonitorInfoW(nint monitor,ref MonitorInfo info);
    [DllImport("kernel32.dll")] static extern nint OpenProcess(uint access,bool inherit,uint pid);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(nint handle);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode)] static extern bool QueryFullProcessImageNameW(nint process,uint format,StringBuilder path,ref uint len);
    [DllImport("kernel32.dll")] static extern bool GetProcessTimes(nint process,out long created,out long exit,out long kernel,out long user);
}
