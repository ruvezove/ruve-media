using System.Runtime.InteropServices;
using System.Security.Cryptography;
using Windows.Graphics.Imaging;
using Windows.Media.Control;
using Windows.Media;
using Windows.Storage.Streams;

namespace Ruve.Media;

sealed class WindowsMedia : IMedia
{
    readonly SemaphoreSlim reading=new(1,1);
    GlobalSystemMediaTransportControlsSessionManager? manager;
    string? artworkTrack;
    DateTimeOffset artworkDeadline;
    Artwork? cached;
    public Artwork? CurrentArtwork()=>Volatile.Read(ref cached);
    readonly SessionSourceRegistry<nint> registry=new();
    Dictionary<nint,GlobalSystemMediaTransportControlsSession> leases=new();
    MediaSource[] sources=[];
    static readonly Dictionary<string,string> labels=new(StringComparer.Ordinal);
    sealed record ActiveSource(string Id,GlobalSystemMediaTransportControlsSession Session);
    async Task<ActiveSource?> Source(bool publish=false)
    {
        if(manager is null)manager=await GlobalSystemMediaTransportControlsSessionManager.RequestAsync();
        var sessions=new Dictionary<nint,GlobalSystemMediaTransportControlsSession>();
        var automatic=manager.GetCurrentSession();
        nint current=automatic is null?0:NativeIdentity(automatic);
        if(current!=0)sessions.TryAdd(current,automatic!);
        bool complete=true;
        foreach(var session in manager.GetSessions()){
            if(sessions.Count>=128){complete=false;break;}
            sessions.TryAdd(NativeIdentity(session),session);
        }
        GC.KeepAlive(leases);
        leases=sessions;
        var values=sessions.Select(x=>(Key:x.Key,Session:x.Value,App:x.Value.SourceAppUserModelId)).ToArray();
        registry.Observe(values.Select(x=>(x.Key,AppLabel(x.App))));
        var active=registry.Active(current);
        if(active is null&&registry.ManualAppId is { } anchor&&complete&&publish){
            var candidates=values.Where(x=>string.Equals(x.App,anchor,StringComparison.Ordinal))
                .Select(x=>(x.Key,(string?)x.App,GetWorkability(x.Session)));
            if(registry.Rebind(candidates,complete)){
                Reset();
                active=registry.Active(current);
            }
        }
        if(publish){
            var duplicates=values.Where(x=>!string.IsNullOrWhiteSpace(x.App)).GroupBy(x=>x.App,StringComparer.Ordinal)
                .Where(g=>g.Count()>1&&g.Count()<=6).SelectMany(g=>g).Take(12).Select(x=>x.Key).ToHashSet();
            var candidates=await Task.WhenAll(values.Select(x=>{
                var row=registry.Find(x.Key)!;
                var candidate=new SourceCandidate(row,x.App,x.Key==current,row.Id==registry.ManualId);
                return duplicates.Contains(x.Key)?DescribeDuplicate(candidate,x.Session):Task.FromResult(candidate);
            }));
            sources=SourcePicker.Rows(candidates);
        }
        if(active is null)return null;
        // Source identity has live-session scope and never falls back when a manual choice disappears.
        foreach(var (key,session) in sessions)
            if(registry.Find(key)?.Id==active.Id){
                string app=session.SourceAppUserModelId;
                // A manual row can never authorize an app inconsistent with the original exact anchor.
                if(registry.ManualAppId is { } pinned&&!string.Equals(pinned,app,StringComparison.Ordinal))return null;
                return new(active.Id,session);
            }
        return null;
    }
    static SourceWorkability GetWorkability(GlobalSystemMediaTransportControlsSession session)
    {
        try{
            var info=session.GetPlaybackInfo();
            var c=info.Controls;
            if(c is null)return SourceWorkability.Unknown;
            bool enabled=c.IsPlayEnabled||c.IsPauseEnabled||c.IsPlayPauseToggleEnabled||c.IsStopEnabled||
                c.IsNextEnabled||c.IsPreviousEnabled||c.IsPlaybackPositionEnabled;
            if(enabled&&info.PlaybackStatus is GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing or
                GlobalSystemMediaTransportControlsSessionPlaybackStatus.Paused or GlobalSystemMediaTransportControlsSessionPlaybackStatus.Stopped)
                return SourceWorkability.Workable;
            if(!enabled&&info.PlaybackStatus is GlobalSystemMediaTransportControlsSessionPlaybackStatus.Closed or
                GlobalSystemMediaTransportControlsSessionPlaybackStatus.Stopped)return SourceWorkability.Inert;
            return SourceWorkability.Unknown;
        }catch(Exception e)when(e is COMException or InvalidOperationException or UnauthorizedAccessException){return SourceWorkability.Unknown;}
    }
    static async Task<SourceCandidate> DescribeDuplicate(SourceCandidate row,GlobalSystemMediaTransportControlsSession session)
    {
        try{
            var info=session.GetPlaybackInfo();
            var c=info.Controls;
            int flags=(c.IsPlayEnabled?1:0)|(c.IsPauseEnabled?2:0)|(c.IsPlayPauseToggleEnabled?4:0)|
                (c.IsStopEnabled?8:0)|(c.IsNextEnabled?16:0)|(c.IsPreviousEnabled?32:0)|(c.IsPlaybackPositionEnabled?64:0)|
                (c.IsShuffleEnabled?128:0)|(c.IsRepeatEnabled?256:0);
            if(flags==0&&info.PlaybackStatus is GlobalSystemMediaTransportControlsSessionPlaybackStatus.Closed or
                GlobalSystemMediaTransportControlsSessionPlaybackStatus.Stopped)
                return row with{Inert=true};
            var t=session.GetTimelineProperties();
            // Exact positive timeline timestamp and duration, identical media, status and capabilities.
            // Uncertain snapshots stay separate, e.g. independent open tabs playing the same song.
            if(t.LastUpdatedTime==default||t.EndTime<=t.StartTime)return row;
            using var limit=new CancellationTokenSource(TimeSpan.FromMilliseconds(180));
            var item=await session.TryGetMediaPropertiesAsync().AsTask(limit.Token);
            if(string.IsNullOrWhiteSpace(item.Title))return row;
            return row with{Mirror=new(Identity("",item),(int)info.PlaybackStatus,flags,t.StartTime.Ticks,t.EndTime.Ticks,
                t.Position.Ticks,t.LastUpdatedTime.UtcTicks)};
        }catch(Exception e)when(e is COMException or InvalidOperationException or UnauthorizedAccessException or OperationCanceledException){
            return row;
        }
    }
    static nint NativeIdentity(GlobalSystemMediaTransportControlsSession session)
    {
        var iid=new Guid("00000000-0000-0000-C000-000000000046");
        Marshal.ThrowExceptionForHR(Marshal.QueryInterface(((WinRT.IWinRTObject)session).NativeObject.ThisPtr,in iid,out nint ptr));
        try{return ptr;}
        finally{Marshal.Release(ptr);}
    }
    static string AppLabel(string id)
    {
        if(labels.TryGetValue(id,out var saved))return saved;
        string name="";
        try{name=Windows.ApplicationModel.AppInfo.GetFromAppUserModelId(id).DisplayInfo.DisplayName;}
        catch(Exception e)when(e is COMException or ArgumentException or InvalidOperationException or NullReferenceException or UnauthorizedAccessException){}
        if(string.IsNullOrWhiteSpace(name)){
            name=id.Split('!')[0].Split('_')[0];
            name=Path.GetFileName(name);
            if(name.EndsWith(".exe",StringComparison.OrdinalIgnoreCase))name=name[..^4];
        }
        name=new string(name.Where(c=>!char.IsControl(c)&&char.GetUnicodeCategory(c)!=System.Globalization.UnicodeCategory.Format).Take(80).ToArray());
        if(string.IsNullOrWhiteSpace(name))name="Плеер Windows";
        if(labels.Count>=128)labels.Clear();
        labels[id]=name;
        return name;
    }
    MediaState Decorate(MediaState state,string? source,string? endpoint)=>state with{
        SourceId=source,Sources=sources,SourceMode=registry.ManualId is null?"auto":"manual",SelectedSourceId=registry.ManualId,
        DefaultAudioEndpoint=endpoint
    };
    public async Task<bool> SelectSource(string? id){
        await reading.WaitAsync();
        try{
            await Source(true);
            if(id is null){
                registry.Pick(null);Reset();return true;
            }
            if(!sources.Any(item=>item.Id==id))return false;
            var selected=leases.FirstOrDefault(x=>registry.Find(x.Key)?.Id==id).Value;
            if(selected is null||!registry.Pick(id,selected.SourceAppUserModelId))return false;
            Reset();return true;
        }catch(Exception e)when(e is COMException or InvalidOperationException or UnauthorizedAccessException){return false;}
        finally{reading.Release();}
    }
    public async Task ResetSource(){
        await reading.WaitAsync();
        try{registry.Clear();leases.Clear();sources=[];Reset();}
        finally{reading.Release();}
    }
    public async Task<MediaState> Read()
    {
        await reading.WaitAsync();
        try{
            int? volume=null;bool? muted=null;string? endpoint=null;
            try{(volume,muted,endpoint)=Audio.ReadDetails();}catch(COMException){}
            MediaState Empty(){Reset();return Decorate(new(volume,muted,null,null,"Unavailable"),null,endpoint);}
            try{
                var source=await Source(true);
                if(source is null)return Empty();
                var session=source.Session;
                var item=await session.TryGetMediaPropertiesAsync();
                string key=Identity(source.Id,item);
                if(artworkTrack!=key || artworkDeadline<DateTimeOffset.UtcNow){
                    if(artworkTrack!=key)Volatile.Write(ref cached,null);
                    artworkTrack=key;
                    Artwork? art=null;
                    try{if(item.Thumbnail is not null)art=await Encode(item.Thumbnail);}catch(Exception e)
                    when(e is COMException or ArgumentException or InvalidOperationException or IOException){}
                    if(Identity(source.Id,await session.TryGetMediaPropertiesAsync())!=key)return Empty();
                    Volatile.Write(ref cached,art);
                    artworkDeadline=DateTimeOffset.UtcNow.AddSeconds(art is null?3:15);
                }
                if((await Source())?.Id!=source.Id)return Empty();
                var info=session.GetPlaybackInfo();
                var timing=session.GetTimelineProperties();
                bool playing=info.PlaybackStatus==GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing;
                double rate=playing?Math.Clamp(info.PlaybackRate??1,0,4):0;
                int? duration=Ms(timing.EndTime-timing.StartTime);
                double elapsed=rate>0?Math.Clamp((DateTimeOffset.UtcNow-timing.LastUpdatedTime).TotalMilliseconds,0,86_400_000):0;
                var position=duration is >0 ? (int?)Math.Clamp((timing.Position-timing.StartTime).TotalMilliseconds+elapsed*rate,0,duration.Value):null;
                var (min,max)=SeekRange(timing,info);
                bool? shuffle=info.IsShuffleActive;
                int? repeat=(int?)info.AutoRepeatMode;
                bool canShuffle=info.Controls.IsShuffleEnabled&&shuffle is not null;
                bool canRepeat=info.Controls.IsRepeatEnabled&&repeat is >=0 and <=2;
                return Decorate(new(volume,muted,Limit(item.Title),Limit(item.Artist),info.PlaybackStatus.ToString(),CurrentArtwork()?.Id,key,position,duration,min,max,
                    info.Controls.IsPlayEnabled,info.Controls.IsPauseEnabled,rate,info.Controls.IsStopEnabled,info.Controls.IsPreviousEnabled,info.Controls.IsNextEnabled,
                    CanShuffle:canShuffle,Shuffle:canShuffle?shuffle:null,CanRepeat:canRepeat,Repeat:canRepeat?repeat:null),source.Id,endpoint);
            }catch(Exception e)when(e is COMException or InvalidOperationException or UnauthorizedAccessException){
                manager=null;sources=[];return Empty();
            }
        }finally{reading.Release();}
    }
    static string Identity(string sourceId,GlobalSystemMediaTransportControlsSessionMediaProperties item)
        =>Convert.ToHexString(SHA256.HashData(System.Text.Json.JsonSerializer.SerializeToUtf8Bytes(new {sourceId,item.Title,item.Artist,item.AlbumTitle,item.TrackNumber,item.AlbumArtist})));
    static int? Ms(TimeSpan t)=>t.TotalMilliseconds is >=0 and <=86_400_000?(int)t.TotalMilliseconds:null;
    static (int?,int?) SeekRange(GlobalSystemMediaTransportControlsSessionTimelineProperties t,GlobalSystemMediaTransportControlsSessionPlaybackInfo info){
        var min=Ms(t.MinSeekTime-t.StartTime);
        var max=Ms(t.MaxSeekTime-t.StartTime);
        var end=Ms(t.EndTime-t.StartTime);
        return info.Controls.IsPlaybackPositionEnabled&&min is not null&&max>min&&max<=end?(min,max):(null,null);
    }
    public async Task<bool> ApplyGuarded(ActionRequest request){
        await reading.WaitAsync();
        try{
            var source=await Source();
            if(source is null||request.SourceId is not null&&request.SourceId!=source.Id)return false;
            var s=source.Session;
            if(Identity(source.Id,await s.TryGetMediaPropertiesAsync())!=request.Track||(await Source())?.Id!=source.Id)return false;
            var info=s.GetPlaybackInfo();
            if(request.Action=="play-pause")return info.Controls.IsPlayPauseToggleEnabled&&await s.TryTogglePlayPauseAsync();
            if(request.Action=="shuffle")return request.SourceId==source.Id&&info.Controls.IsShuffleEnabled&&info.IsShuffleActive is not null&&
                request.Value is 0 or 1&&await s.TryChangeShuffleActiveAsync(request.Value==1);
            if(request.Action=="repeat")return request.SourceId==source.Id&&info.Controls.IsRepeatEnabled&&info.AutoRepeatMode is not null&&
                request.Value is >=0 and <=2&&await s.TryChangeAutoRepeatModeAsync((MediaPlaybackAutoRepeatMode)request.Value.Value);
            if(request.Action=="play")return info.Controls.IsPlayEnabled&&await s.TryPlayAsync();
            if(request.Action=="pause")return info.Controls.IsPauseEnabled&&await s.TryPauseAsync();
            if(request.Action=="stop")return info.Controls.IsStopEnabled&&await s.TryStopAsync();
            if(request.Action=="previous")return info.Controls.IsPreviousEnabled&&await s.TrySkipPreviousAsync();
            if(request.Action=="next")return info.Controls.IsNextEnabled&&await s.TrySkipNextAsync();
            if(request.Action!="seek"||request.Value is not int position)return false;
            var timing=s.GetTimelineProperties();
            var (min,max)=SeekRange(timing,info);
            return min is not null&&position>=min&&position<=max&&await s.TryChangePlaybackPositionAsync((timing.StartTime+TimeSpan.FromMilliseconds(position)).Ticks);
        }catch(Exception e)when(e is COMException or InvalidOperationException or UnauthorizedAccessException){return false;}
        finally{reading.Release();}
    }
    void Reset(){artworkTrack=null;Volatile.Write(ref cached,null);}
    static string? Limit(string? s)=>string.IsNullOrWhiteSpace(s)?null:s[..Math.Min(256,s.Length)];
    static async Task<Artwork?> Encode(IRandomAccessStreamReference image)
    {
        using var input=await image.OpenReadAsync();
        if(input.Size is 0 or >2_000_000)return null;
        var decoder=await BitmapDecoder.CreateAsync(input);
        if(decoder.PixelWidth is 0 or >2048||decoder.PixelHeight is 0 or >2048)return null;
        double factor=Math.Min(1,320d/Math.Max(decoder.PixelWidth,decoder.PixelHeight));
        uint width=(uint)Math.Max(1,Math.Round(decoder.PixelWidth*factor));
        uint height=(uint)Math.Max(1,Math.Round(decoder.PixelHeight*factor));
        var pixel=await decoder.GetPixelDataAsync(BitmapPixelFormat.Bgra8,BitmapAlphaMode.Ignore,
            new BitmapTransform{ScaledWidth=width,ScaledHeight=height,InterpolationMode=BitmapInterpolationMode.Fant},
            ExifOrientationMode.IgnoreExifOrientation,ColorManagementMode.ColorManageToSRgb);
        using var output=new InMemoryRandomAccessStream();
        var encoder=await BitmapEncoder.CreateAsync(BitmapEncoder.JpegEncoderId,output);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8,BitmapAlphaMode.Ignore,width,height,96,96,pixel.DetachPixelData());
        await encoder.FlushAsync();
        if(output.Size is 0 or >250000)return null;
        using var reader=new DataReader(output.GetInputStreamAt(0));
        uint bytes=(uint)output.Size;
        if(await reader.LoadAsync(bytes)!=bytes)return null;
        var jpeg=new byte[bytes];reader.ReadBytes(jpeg);
        return new(Convert.ToHexString(SHA256.HashData(jpeg)),jpeg);
    }
    public async Task<bool> Apply(string action,int? value)
    {
        await reading.WaitAsync();
        try{
            switch(action){
                case "volume": Audio.SetVolume(value!.Value); return true;
                case "mute": Audio.SetMute(value==1); return Audio.Read().Item2==(value==1);
                case "display-off": return DisplayPower.Request();
            }
            var s=(await Source())?.Session;
            if(s is null||registry.ManualRebound)return false;
            return action switch{
                "play-pause"=>await s.TryTogglePlayPauseAsync(),
                "previous"=>await s.TrySkipPreviousAsync(),
                "next"=>await s.TrySkipNextAsync(),
                _=>false
            };
        }catch(Exception e)when(e is COMException or InvalidOperationException or UnauthorizedAccessException){
            return false;
        }finally{reading.Release();}
    }
}
static partial class DisplayPower
{
    [DllImport("user32.dll",SetLastError=true)]
    static extern IntPtr SendMessageTimeoutW(IntPtr hwnd,uint msg,nuint wparam,nint lparam,uint flags,uint timeout,out nuint result);
    public static bool Request()=>SendMessageTimeoutW(new(0xffff),0x0112,0xF170,2,0x0002,100,out _)!=IntPtr.Zero;
}

static class Audio
{
    static readonly Guid Enumer=new("BCDE0395-E52F-467C-8E3D-C4579291692E");
    static readonly Guid Endpoint=new("5CDF2C82-841E-4546-9722-0CF74078229A");
    internal static (int,bool) Read()=>With(a=>{a.GetMasterVolumeLevelScalar(out float v);a.GetMute(out var b);return ((int)Math.Round(v*100),b);});
    internal static (int,bool,string?) ReadDetails()=>WithDevice((a,d)=>{
        a.GetMasterVolumeLevelScalar(out float v);a.GetMute(out var b);
        return ((int)Math.Round(v*100),b,DeviceLabel(d));
    });
    static string? DeviceLabel(IMMDevice device){
        IPropertyStore? store=null;
        try{
            device.OpenPropertyStore(0,out store);
            var name=new PropertyKey{Format=new("A45C254E-DF1C-4EFD-8020-67D146A850E0"),Id=14};
            store.GetValue(ref name,out var prop);
            try{
                if(prop.Type!=31||prop.Pointer==0)return null;
                var text=Marshal.PtrToStringUni(prop.Pointer);
                return text is null?null:new string(text.Where(c=>!char.IsControl(c)).Take(100).ToArray());
            }finally{PropVariantClear(ref prop);}
        }catch(COMException){return null;}
        finally{if(store is not null)Marshal.ReleaseComObject(store);}
    }
    internal static void SetVolume(int v)=>With(a=>{var g=Guid.Empty;a.SetMasterVolumeLevelScalar(v/100f,ref g);return true;});
    internal static void SetMute(bool b)=>With(a=>{var g=Guid.Empty;a.SetMute(b,ref g);return true;});
    static T With<T>(Func<IAudioEndpointVolume,T> f)=>WithDevice((a,_)=>f(a));
    static T WithDevice<T>(Func<IAudioEndpointVolume,IMMDevice,T> f)
    {
        var o=(IMMDeviceEnumerator)Activator.CreateInstance(Type.GetTypeFromCLSID(Enumer,true)!)!;
        IMMDevice? d=null;
        object? a=null;
        try{o.GetDefaultAudioEndpoint(0,1,out d);var iid=Endpoint;d.Activate(ref iid,23,IntPtr.Zero,out a);return f((IAudioEndpointVolume)a,d);}
        finally{if(a is not null)Marshal.ReleaseComObject(a);if(d is not null)Marshal.ReleaseComObject(d);Marshal.ReleaseComObject(o);}
    }

    [ComImport,Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator {
        void EnumAudioEndpoints(int a,uint b,out IntPtr c);
        void GetDefaultAudioEndpoint(int flow,int role,out IMMDevice dev);
    }
    [ComImport,Guid("D666063F-1587-4E43-81F1-B948E807363F"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice {
        void Activate(ref Guid a,int b,IntPtr c,[MarshalAs(UnmanagedType.IUnknown)] out object d);
        void OpenPropertyStore(uint access,out IPropertyStore store);
    }
    [StructLayout(LayoutKind.Sequential)]
    struct PropertyKey{public Guid Format;public uint Id;}
    [StructLayout(LayoutKind.Explicit,Size=24)]
    struct PropVariant{
        [FieldOffset(0)] public ushort Type;
        [FieldOffset(8)] public nint Pointer;
    }
    [DllImport("ole32.dll")]
    static extern int PropVariantClear(ref PropVariant value);
    [ComImport,Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPropertyStore{
        void GetCount(out uint count);
        void GetAt(uint i,out PropertyKey key);
        void GetValue(ref PropertyKey key,out PropVariant value);
    }
    [ComImport,Guid("5CDF2C82-841E-4546-9722-0CF74078229A"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioEndpointVolume {
        void RegisterControlChangeNotify(IntPtr p);
        void UnregisterControlChangeNotify(IntPtr p);
        void GetChannelCount(out uint n);
        void SetMasterVolumeLevel(float v, ref Guid g);
        void SetMasterVolumeLevelScalar(float v, ref Guid g);
        void GetMasterVolumeLevel(out float v);
        void GetMasterVolumeLevelScalar(out float v);
        void SetChannelVolumeLevel(uint n,float v,ref Guid g);
        void SetChannelVolumeLevelScalar(uint n,float v,ref Guid g);
        void GetChannelVolumeLevel(uint n,out float v);
        void GetChannelVolumeLevelScalar(uint n,out float v);
        void SetMute([MarshalAs(UnmanagedType.Bool)] bool b,ref Guid g);
        void GetMute([MarshalAs(UnmanagedType.Bool)] out bool b);
    }
}
