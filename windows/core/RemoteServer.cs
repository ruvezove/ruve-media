using System.Net;
using System.Net.NetworkInformation;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Microsoft.Extensions.Logging;

namespace Ruve.Media;

public sealed record MediaState(int? Volume, bool? Muted, string? Title, string? Artist, string Playback, string? ArtworkId=null, string? Track=null, int? PositionMs=null, int? DurationMs=null, int? SeekMinMs=null, int? SeekMaxMs=null, bool CanPlay=false, bool CanPause=false, double Rate=0, bool CanStop=false, bool? CanPrevious=null, bool? CanNext=null, bool WallpaperAvailable=false,
    string? SourceId=null, MediaSource[]? Sources=null, string? SourceMode=null, string? SelectedSourceId=null,
    string? DefaultAudioEndpoint=null, bool CanShuffle=false, bool? Shuffle=null, bool CanRepeat=false, int? Repeat=null,string? PcIdentityKey=null,string? PcIdentitySignature=null,bool PresentationSupported=false,bool PresentationEnabled=false,bool ClipboardEnabled=false,bool FilesEnabled=false,long FileMaxBytes=0);
public sealed record MediaSource(string Id,string Label)
{
    public static bool ValidId(string? id)=>id is {Length:32}&&id.All(c=>c is >= '0' and <= '9' or >= 'a' and <= 'f');
}
public interface IWallpaperSource
{
    Task<Artwork?> Read();
    void Clear();
}
public sealed record Artwork(string Id,byte[] Jpeg);
public interface IMedia
{
    Task<MediaState> Read();
    Task<bool> Apply(string action, int? value);
    Task<bool> ApplyGuarded(ActionRequest request)=>Task.FromResult(false);
    Artwork? CurrentArtwork();
    Task<bool> SelectSource(string? id)=>Task.FromResult(false);
    Task ResetSource()=>Task.CompletedTask;
}
public sealed record Pair(string Label, string Hash);
public sealed record ListenChoice(IPAddress Address, int Prefix, string Adapter, bool Tailnet=false, bool Bluetooth=false)
{
    public override string ToString() => Bluetooth?"Bluetooth · напрямую": $"{Address}/{Prefix}  ·  {Adapter}";
    public static bool IsPrivate(IPAddress a)
    {
        if(a.AddressFamily != System.Net.Sockets.AddressFamily.InterNetwork) return false;
        var b=a.GetAddressBytes();
        return b[0]==10 || b[0]==192 && b[1]==168 || b[0]==172 && b[1]>=16 && b[1]<=31;
    }
    public static bool IsTailnet(IPAddress a) { if(a.AddressFamily!=System.Net.Sockets.AddressFamily.InterNetwork)return false; var b=a.GetAddressBytes();return b[0]==100&&b[1] is >=64 and <=127; }
    public static IReadOnlyList<ListenChoice> Choices() =>
        NetworkInterface.GetAllNetworkInterfaces()
         .Where(n=>n.OperationalStatus==OperationalStatus.Up)
         .SelectMany(n=>{
             bool tail=n.Name.Equals("Tailscale",StringComparison.OrdinalIgnoreCase)||n.Description.Contains("Tailscale Tunnel",StringComparison.OrdinalIgnoreCase);
             bool lan=n.NetworkInterfaceType is NetworkInterfaceType.Wireless80211 or NetworkInterfaceType.Ethernet or NetworkInterfaceType.GigabitEthernet or NetworkInterfaceType.FastEthernetFx or NetworkInterfaceType.FastEthernetT;
             return n.GetIPProperties().UnicastAddresses.Where(u=>tail?IsTailnet(u.Address):lan&&IsPrivate(u.Address)&&u.PrefixLength is >=8 and <=30)
              .Select(u=>new ListenChoice(u.Address,tail?10:u.PrefixLength,n.Name,tail));
         }).ToArray();
    public bool Allows(IPAddress? remote)
    {
        if(remote is null || remote.AddressFamily != Address.AddressFamily) return false;
        if(IPAddress.IsLoopback(Address))return IPAddress.IsLoopback(remote); // isolated integration tests only, not selectable
        if(Tailnet){if(!IsTailnet(remote)||!IsTailnet(Address))return false;}
        else if(!IsPrivate(remote)||!IsPrivate(Address))return false;
        var ip=Address.GetAddressBytes();var other=remote.GetAddressBytes();
        int left=Prefix;
        for(int k=0; k<4 && left>0; k++,left-=8){
            int mask=left>=8?255:(255<<(8-left))&255;
            if((ip[k]&mask)!=(other[k]&mask))return false;
        }
        return true;
    }
}
public sealed record PairRequest(string? Code, string? Label);
public sealed record ActionRequest(string? Action,int? Value,string? Track=null,string? SourceId=null);
public readonly record struct BridgePermissions(long Revision,bool Paired,bool CanPresent,bool Presentation,bool Wallpaper,bool Clipboard=false,bool Files=false,bool YasbSupported=false,bool YasbEnabled=false,bool MonitorSupported=false,bool MonitorEnabled=false,bool FindPhoneEnabled=false,bool ContactsEnabled=false,bool PhoneNoticesEnabled=false,bool PhoneNoticesSupported=false);
public sealed class RemoteServer : IAsyncDisposable
{
    public const int DefaultPort=47761;
    readonly ListenChoice listen;
    public PhoneRelay Phone { get; } = new();
    public PeerTransfer Transfer {get;}
    readonly YasbIntegration yasb;
    readonly SftpAccess sftp;
    readonly MonitorAccess monitor;
    readonly FindPhoneRelay findPhone;
    readonly PhoneNoticeRelay phoneNotices;
    public ContactBroker Contacts {get;}
    readonly int port;
    readonly X509Certificate2 cert;
    readonly IMedia media;
    readonly IWallpaperSource? wallpaper;
    readonly PcIdentityProof? identity;
    readonly PresentationAccess presentation;
    public BridgePermissions PermissionSnapshot(){
        lock(gate)return new(pairGeneration,!disposed&&pair is not null,PresentationSupported,PresentationEnabled,shareWallpaper,Transfer.ClipboardEnabled,Transfer.FilesEnabled,yasb.Supported,yasb.Enabled,monitor.Supported,monitor.Enabled,findPhone.Enabled,Contacts.Enabled,phoneNotices.Enabled,!listen.Bluetooth);
    }
    public bool ApplyPermissions(long revision,bool enablePresentation,bool enableWallpaper,bool clipboard=false,bool files=false,bool yasbEnabled=false,bool monitorEnabled=false,bool findPhoneEnabled=false,bool contactsEnabled=false,bool phoneNoticesEnabled=false){
        lock(gate){
            if(disposed||pair is null||revision!=pairGeneration||
                enablePresentation&&!PresentationSupported||enableWallpaper&&wallpaper is null||monitorEnabled&&!monitor.Supported||phoneNoticesEnabled&&listen.Bluetooth)return false;
            if(!yasb.Enable(yasbEnabled))return false;
            if(PresentationEnabled!=enablePresentation)EnablePresentation(enablePresentation);
            if(shareWallpaper!=enableWallpaper)ShareWallpaper(enableWallpaper);
            Transfer.SetPermissions(clipboard,files);monitor.Enable(monitorEnabled);findPhone.Enable(findPhoneEnabled);Contacts.Enable(contactsEnabled);phoneNotices.Enable(phoneNoticesEnabled);
            return true;
        }
    }
    public BulkPermissionPlan? BulkPermissions(){
        lock(gate){
            if(disposed||pair is null)return null;
            var available=BulkPermission.Clipboard|BulkPermission.Files|BulkPermission.FindPhone;
            var enabled=BulkPermission.None;
            if(PresentationSupported)available|=BulkPermission.Presentation;
            if(wallpaper is not null)available|=BulkPermission.Wallpaper;
            if(yasb.ReadyForBulk)available|=BulkPermission.Yasb;
            if(monitor.Supported)available|=BulkPermission.Monitor;
            if(!listen.Bluetooth)available|=BulkPermission.Notices|BulkPermission.Contacts;
            if(PresentationEnabled)enabled|=BulkPermission.Presentation;
            if(shareWallpaper)enabled|=BulkPermission.Wallpaper;
            if(Transfer.ClipboardEnabled)enabled|=BulkPermission.Clipboard;
            if(Transfer.FilesEnabled)enabled|=BulkPermission.Files;
            if(yasb.Enabled)enabled|=BulkPermission.Yasb;
            if(monitor.Enabled)enabled|=BulkPermission.Monitor;
            if(findPhone.Enabled)enabled|=BulkPermission.FindPhone;
            if(Contacts.Enabled)enabled|=BulkPermission.Contacts;
            if(phoneNotices.Enabled)enabled|=BulkPermission.Notices;
            return new(pairGeneration,pair.Label,available,enabled){Scope=this};
        }
    }
    public BulkPermissionResult EnableBulk(BulkPermissionPlan plan,bool confirmed){
        if(!confirmed)return BulkPermissionResult.Cancelled;
        lock(gate){
            var current=BulkPermissions();
            if(current is null||!ReferenceEquals(plan.Scope,this)||plan.Revision!=current.Revision||plan.Peer!=current.Peer||plan.Available!=current.Available)
                return BulkPermissionResult.Stale;
            if(current.Pending==BulkPermission.None)return BulkPermissionResult.Unchanged;
            if(plan.Enabled!=current.Enabled)return BulkPermissionResult.Stale;
            var target=current.Available|current.Enabled;
            bool Has(BulkPermission flag)=>(target&flag)!=0;
            bool yasbWasEnabled=yasb.Enabled;
            if(Has(BulkPermission.Yasb)&&!yasb.EnableForBulk())return BulkPermissionResult.Unavailable;
            if(ApplyPermissions(current.Revision,Has(BulkPermission.Presentation),Has(BulkPermission.Wallpaper),Has(BulkPermission.Clipboard),Has(BulkPermission.Files),
                Has(BulkPermission.Yasb),Has(BulkPermission.Monitor),Has(BulkPermission.FindPhone),Has(BulkPermission.Contacts),Has(BulkPermission.Notices)))return BulkPermissionResult.Applied;
            if(!yasbWasEnabled&&yasb.Enabled)yasb.Enable(false);
            return BulkPermissionResult.Unavailable;
        }
    }
    public bool PresentationSupported=>presentation.Supported;
    public bool PresentationEnabled=>presentation.Enabled;
    public bool EnablePresentation(bool enable){
        lock(gate){
            if(enable&&(disposed||pair is null))return false;
            return presentation.Enable(enable);
        }
    }
    bool shareWallpaper;
    long wallpaperRevision;
    public const int WallpaperMaxBytes=160*1024;
    public bool WallpaperShared {get {lock(gate)return !disposed&&pair is not null&&shareWallpaper;}}
    public bool ShareWallpaper(bool enable)
    {
        lock(gate){
            if(enable&&(wallpaper is null||disposed||pair is null))return false;
            shareWallpaper=enable;wallpaperRevision++;
            if(!enable)wallpaper?.Clear();
            return true;
        }
    }
    readonly Func<string,Task<bool>> approve;
    readonly Func<Pair?,Task> save;
    readonly TimeProvider clock;
    readonly TimeSpan approvalTimeout;
    readonly object gate=new();
    readonly SemaphoreSlim operations=new(1,1);
    readonly Dictionary<string,long> nonces=new();
    readonly Queue<long> requests=new();
    readonly Queue<long> arrivals=new();
    bool pending, disposed;
    long pairGeneration;
    byte[]? pairing;
    DateTimeOffset expires;
    Pair? pair;
    WebApplication? app;

    public RemoteServer(ListenChoice listen,int port,X509Certificate2 certificate,IMedia media,Pair? existing,
        Func<string,Task<bool>> approve,Func<Pair?,Task> save,TimeProvider? clock=null,TimeSpan? approvalTimeout=null,IWallpaperSource? wallpaper=null,PcIdentityProof? identity=null,IPresentationProvider? presentationProvider=null,IYasbLocal? yasbLocal=null,ISftpHost? sftpHost=null,IMonitorSource? monitorSource=null)
    {
        this.listen=listen;Transfer=new(listen.Bluetooth?PeerTransfer.BluetoothFileLimit:PeerTransfer.NetworkFileLimit);this.port=port;cert=certificate;this.media=media;pair=existing;this.approve=approve;this.save=save;
        this.wallpaper=wallpaper;this.identity=identity;presentation=new(presentationProvider);yasb=new(yasbLocal);this.clock=clock??TimeProvider.System;this.approvalTimeout=approvalTimeout??TimeSpan.FromSeconds(55);sftp=new(sftpHost,listen,this.clock);monitor=new(monitorSource,this.clock);findPhone=new(this.clock);Contacts=new(this.clock);phoneNotices=new(this.clock);
    }
    public string? PairedLabel {get{lock(gate)return pair?.Label;}}
    public static string Token(int n) => Convert.ToBase64String(RandomNumberGenerator.GetBytes(n)).TrimEnd('=').Replace('+','-').Replace('/','_');
    static byte[] Digest(string value)=>SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(value));
    public static string Pin(X509Certificate2 c)=>Convert.ToHexString(SHA256.HashData(c.RawData));
    public static X509Certificate2 LoadServerCertificate(byte[] pfx)
    {
        // Schannel cannot access ephemeral private keys. Use a Windows user key
        // container owned by the certificate lifetime; do not persist it independently.
        var flags=OperatingSystem.IsWindows()?X509KeyStorageFlags.UserKeySet:X509KeyStorageFlags.EphemeralKeySet;
        return X509CertificateLoader.LoadPkcs12(pfx,"",flags|X509KeyStorageFlags.Exportable);
    }
    public static X509Certificate2 CreateCertificate(IPAddress address)
    {
        using var rsa=RSA.Create(2048);
        var req=new CertificateRequest("CN=Ruve Media Local",rsa,HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1);
        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(false,false,0,true));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature|X509KeyUsageFlags.KeyEncipherment,true));
        var san=new SubjectAlternativeNameBuilder();san.AddIpAddress(address);req.CertificateExtensions.Add(san.Build());
        var oids=new OidCollection{new Oid("1.3.6.1.5.5.7.3.1")};
        req.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(oids,false));
        using var temp=req.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-10),DateTimeOffset.UtcNow.AddYears(5));
        var pfx=temp.Export(X509ContentType.Pfx);
        try{return LoadServerCertificate(pfx);}
        finally{CryptographicOperations.ZeroMemory(pfx);}
    }
    public string NewPairCode()
    {
        lock(gate){
            if(disposed||pending)throw new InvalidOperationException("Сопряжение уже открыто.");
            if(pair is not null)throw new InvalidOperationException("Сначала отзови старую пару.");
            var code=Token(24);
            pairing=Digest(code);
            expires=clock.GetUtcNow().AddMinutes(2);
            pairGeneration++;
            var json=JsonSerializer.SerializeToUtf8Bytes(new { host=listen.Address.ToString(),port,pin=Pin(cert),code,scope=listen.Bluetooth?"bluetooth":listen.Tailnet?"tailscale":"lan",prefix=listen.Prefix,exp=expires.ToUnixTimeSeconds() });
            return "RM1."+Convert.ToBase64String(json).TrimEnd('=').Replace('+','-').Replace('/','_');
        }
    }
    public void ClosePairing()
    {
        lock(gate){pairing=null;pairGeneration++;}
    }
    public async Task Forget()
    {
        await operations.WaitAsync();
        try{ Phone.Clear(); lock(gate){ShareWallpaper(false);EnablePresentation(false);yasb.Enable(false);Transfer.SetPermissions(false,false);sftp.Reset();monitor.Enable(false);findPhone.Enable(false);Contacts.Enable(false);phoneNotices.Enable(false);phoneNotices.Watch(false);pair=null;pairing=null;nonces.Clear();pairGeneration++;} await media.ResetSource(); await save(null); }
        finally{operations.Release();}
    }
    public async Task Start(CancellationToken cancellationToken=default)
    {
        var b=WebApplication.CreateSlimBuilder(new WebApplicationOptions{Args=Array.Empty<string>()});
        b.Logging.ClearProviders();
        b.Configuration.Sources.Clear();
        b.WebHost.ConfigureKestrel(k=>{
            k.AddServerHeader=false;
            k.Limits.MaxConcurrentConnections=12;
            k.Limits.MaxRequestBodySize=2048;
            k.Limits.MaxRequestHeadersTotalSize=4096;
            k.Limits.MaxRequestHeaderCount=24;
            k.Limits.RequestHeadersTimeout=TimeSpan.FromSeconds(5);
            k.Limits.KeepAliveTimeout=TimeSpan.FromSeconds(15);
            k.Listen(listen.Address,port,e=>{
                e.Protocols=HttpProtocols.Http1;
                e.UseHttps(h=>{h.ServerCertificate=cert;h.SslProtocols=SslProtocols.Tls12|SslProtocols.Tls13;h.HandshakeTimeout=TimeSpan.FromSeconds(5);});
            });
        });
        var a=b.Build();
        a.Use(async (c,next)=>{
            c.Response.Headers.CacheControl="no-store";
            c.Response.Headers.XContentTypeOptions="nosniff";
            if(!listen.Address.Equals(c.Connection.LocalIpAddress)||!listen.Allows(c.Connection.RemoteIpAddress) || c.Request.Host.Host != listen.Address.ToString() ||
               (!listen.Bluetooth&&(c.Request.Host.Port ?? 443)!=port) || c.Request.Headers.ContainsKey("Origin") || c.Request.QueryString.HasValue){
                c.Response.StatusCode=403;return;
            }
            lock(gate){
                long now=DateTimeOffset.UtcNow.ToUnixTimeSeconds();
                while(arrivals.TryPeek(out var first)&&first<now-10)arrivals.Dequeue();
                if(arrivals.Count>=100){c.Response.StatusCode=429;return;}
                arrivals.Enqueue(now);
            }
            await next(c);
        });
        a.MapGet("/probe",()=>Results.Json(new { protocol=2, time=clock.GetUtcNow().ToUnixTimeSeconds() }));
        a.MapPost("/pair", (Func<HttpContext,Task<IResult>>)PairEndpoint);
        a.MapGet("/state", (Func<HttpContext,Task<IResult>>)StateEndpoint);
        a.MapPost("/phone", (Func<HttpContext,Task<IResult>>)PhoneEndpoint);
        a.MapGet("/artwork/{id}", ArtworkEndpoint);
        a.MapGet("/wallpaper", (Func<HttpContext,Task<IResult>>)WallpaperEndpoint);
        a.MapGet("/presentation", (Func<HttpContext,Task<IResult>>)PresentationRead);
        a.MapPost("/presentation", (Func<HttpContext,Task<IResult>>)PresentationMove);
        a.MapGet("/integration/yasb", YasbRead);
        a.MapPost("/integration/yasb", (Func<HttpContext,Task<IResult>>)YasbWrite);
        a.MapGet("/monitor", (Func<HttpContext,Task<IResult>>)MonitorRead);
        a.MapPost("/contacts/open", (Func<HttpContext,Task<IResult>>)(c=>ContactEndpoint(c,"open",["v","nonce"])));
        a.MapPost("/contacts/poll", (Func<HttpContext,Task<IResult>>)(c=>ContactEndpoint(c,"poll",["v","leaseId"])));
        a.MapPost("/contacts/answer", (Func<HttpContext,Task<IResult>>)(c=>ContactEndpoint(c,"answer",["v","leaseId","requestId","rows"])));
        a.MapPost("/contacts/sync", (Func<HttpContext,Task<IResult>>)(c=>ContactEndpoint(c,"sync",["v","leaseId","offset","last","rows"])));
        a.MapPost("/contacts/close", (Func<HttpContext,Task<IResult>>)(c=>ContactEndpoint(c,"close",["v","leaseId"])));
        a.MapPost("/phone-notices/report",(Func<HttpContext,Task<IResult>>)PhoneNoticesEndpoint);
        a.MapPost("/find-phone/report", (Func<HttpContext,Task<IResult>>)FindPhoneEndpoint);
        a.MapGet("/sftp", SftpRead);
        a.MapPost("/sftp/request", (Func<HttpContext,Task<IResult>>)SftpRequest);
        a.MapPost("/sftp/lease", (Func<HttpContext,Task<IResult>>)SftpLeaseRequest);
        a.MapPost("/sftp/revoke", (Func<HttpContext,Task<IResult>>)SftpRevoke);
        a.MapGet("/clipboard", ClipboardRead);
        a.MapPost("/clipboard", (Func<HttpContext,Task<IResult>>)ClipboardPush);
        a.MapGet("/files", FilesRead);
        a.MapPost("/files/offer", (Func<HttpContext,Task<IResult>>)FileOffer);
        a.MapPost("/files/cancel/{id}", (Func<HttpContext,string,Task<IResult>>)FileCancel);
        a.MapPost("/files/upload/{id}", (Func<HttpContext,string,Task<IResult>>)FileUpload);
        a.MapGet("/files/download/{id}", (Func<HttpContext,string,Task>)FileDownload);
        a.MapPost("/action", (Func<HttpContext,Task<IResult>>)ActionEndpoint);
        try{await a.StartAsync(cancellationToken);app=a;}catch{await a.DisposeAsync();throw;}
    }
    async Task<IResult> PairEndpoint(HttpContext c)
    {
        PairRequest? body;
        try{body=await c.Request.ReadFromJsonAsync<PairRequest>(c.RequestAborted);}
        catch(Exception x)when(x is JsonException or InvalidOperationException or Microsoft.AspNetCore.Http.BadHttpRequestException){return Results.BadRequest();}
        if(body?.Code is not {Length:32} || body.Label is not {Length:>0 and <=40} ||
           body.Label.Any(ch=>char.IsControl(ch)||char.GetUnicodeCategory(ch)==System.Globalization.UnicodeCategory.Format))
            return Results.BadRequest();
        long generation;
        lock(gate){
            if(disposed||pairing is null||!CryptographicOperations.FixedTimeEquals(pairing,Digest(body.Code)))
                return PairError(403,"code_unavailable");
            if(clock.GetUtcNow()>=expires)return PairError(410,"code_expired");
            if(pair is not null||pending)return PairError(409,"already_pending");
            pairing=null; pending=true; generation=pairGeneration;
        }
        try{
            using var limit=CancellationTokenSource.CreateLinkedTokenSource(c.RequestAborted);
            limit.CancelAfter(approvalTimeout);
            if(!await approve(body.Label).WaitAsync(limit.Token))return PairError(403,"declined");
            await operations.WaitAsync(limit.Token);
            try{
                lock(gate) if(disposed||generation!=pairGeneration||
                    clock.GetUtcNow()>=expires||pair is not null)return PairError(410,"code_expired");
                var token=Token(32);
                var confirmed=new Pair(body.Label,Convert.ToHexString(Digest(token)));
                await save(confirmed);
                lock(gate)pair=confirmed;
                return Results.Json(new {token});
            } finally{operations.Release();}
        }catch(OperationCanceledException){return PairError(408,"confirmation_timeout");}
        catch(IOException){return Results.StatusCode(503);}
        finally{lock(gate) pending=false;}
    }
    static IResult PairError(int status,string reason)=>Results.Json(new {reason},statusCode:status);
    int Authorize(HttpContext c)
    {
        var header=c.Request.Headers.Authorization.ToString();
        var nonce=c.Request.Headers["X-Ruve-Nonce"].ToString();
        var t=c.Request.Headers["X-Ruve-Time"].ToString();
        if(header.Length!=50||!header.StartsWith("Bearer ",StringComparison.Ordinal)||
           nonce.Length!=32||!nonce.All(char.IsAsciiHexDigit)||!long.TryParse(t,out var stamp))return 401;
        lock(gate){
            if(disposed||pair is null||!CryptographicOperations.FixedTimeEquals(Convert.FromHexString(pair.Hash),Digest(header[7..])))return 401;
            long now=DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            if(stamp<now-120||stamp>now+120)return 401;
            while(requests.TryPeek(out var first)&&first<now-10)requests.Dequeue();
            if(requests.Count>=60)return 429;
            requests.Enqueue(now);
            foreach(var old in nonces.Where(x=>x.Value<now).Select(x=>x.Key).ToArray())nonces.Remove(old);
            if(nonces.Count>=2048)return 429;
            if(!nonces.TryAdd(nonce.ToUpperInvariant(),stamp+120))return 409;
            return 200;
        }
    }
    async Task<IResult> PhoneEndpoint(HttpContext c)
    {
        var limit=c.Features.Get<Microsoft.AspNetCore.Http.Features.IHttpMaxRequestBodySizeFeature>();
        if(limit is {IsReadOnly:false})limit.MaxRequestBodySize=16*1024;
        PhoneReport? body;
        try{body=await c.Request.ReadFromJsonAsync<PhoneReport>(c.RequestAborted);}
        catch(Exception e)when(e is JsonException or InvalidOperationException or Microsoft.AspNetCore.Http.BadHttpRequestException){return Results.BadRequest();}
        if(body is null||!PhoneRelay.Valid(body))return Results.BadRequest();
        await operations.WaitAsync(c.RequestAborted);
        try{
            int status=Authorize(c);
            if(status!=200)return Results.StatusCode(status);
            var state=Decorate(await media.Read());
            var command=Phone.Exchange(body.State,body.Sharing,body.Sources,body.SourceMode,body.SelectedSourceId);
            return Results.Json(new {state,command});
        }finally{operations.Release();}
    }
    MediaState Decorate(MediaState state)=>state with { WallpaperAvailable=WallpaperShared,
        PcIdentityKey=identity?.Key,PcIdentitySignature=identity?.Signature,
        PresentationSupported=PresentationSupported,PresentationEnabled=PresentationEnabled,
        ClipboardEnabled=Transfer.ClipboardEnabled,FilesEnabled=Transfer.FilesEnabled,FileMaxBytes=Transfer.FileMaxBytes };
    async Task<IResult> StateEndpoint(HttpContext c)
    {
        int status=Authorize(c);
        if(status!=200)return Results.StatusCode(status);
        return Results.Json(Decorate(await media.Read()));
    }
    static void Private(HttpContext c)=>c.Response.Headers.CacheControl="private, no-store";
    bool CurrentPair(long revision)=>!disposed&&pair is not null&&revision==pairGeneration;
    static void BodyLimit(HttpContext c,long size){
        var limit=c.Features.Get<Microsoft.AspNetCore.Http.Features.IHttpMaxRequestBodySizeFeature>();
        if(limit is {IsReadOnly:false})limit.MaxRequestBodySize=size;
    }
    static Task<Dictionary<string,JsonElement>?> StrictObject(HttpContext c,long size,params string[] fields)=>StrictObject(c,size,fields,null);
    static async Task<Dictionary<string,JsonElement>?> StrictObject(HttpContext c,long size,string[] fields,string[]? alternate){
        BodyLimit(c,size);
        try{
            if(!c.Request.HasJsonContentType())return null;
            using var doc=await JsonDocument.ParseAsync(c.Request.Body,new JsonDocumentOptions{MaxDepth=4},c.RequestAborted);
            if(doc.RootElement.ValueKind!=JsonValueKind.Object)return null;
            var result=new Dictionary<string,JsonElement>(StringComparer.Ordinal);
            foreach(var p in doc.RootElement.EnumerateObject())
                if(!(fields.Contains(p.Name,StringComparer.Ordinal)||alternate?.Contains(p.Name,StringComparer.Ordinal)==true)||!result.TryAdd(p.Name,p.Value.Clone()))return null;
            return (result.Count==fields.Length&&fields.All(result.ContainsKey)||alternate is not null&&result.Count==alternate.Length&&alternate.All(result.ContainsKey))?result:null;
        }catch(Exception e)when(e is JsonException or InvalidOperationException or Microsoft.AspNetCore.Http.BadHttpRequestException){return null;}
    }
    IResult YasbRead(HttpContext c){
        if(c.Request.Path.Value!="/integration/yasb")return Results.NotFound();
        lock(gate){int status=Authorize(c);if(status!=200)return Results.StatusCode(status);Private(c);return Results.Json(yasb.Read());}
    }
    async Task<IResult> YasbWrite(HttpContext c){
        if(c.Request.Path.Value!="/integration/yasb")return Results.NotFound();
        long generation;
        lock(gate){int status=Authorize(c);if(status!=200)return Results.StatusCode(status);generation=pairGeneration;}
        Private(c);
        var o=await StrictObject(c,1024,"powerCarouselEnabled","revision");
        if(o is null||o["powerCarouselEnabled"].ValueKind is not (JsonValueKind.True or JsonValueKind.False)||
           o["revision"].ValueKind!=JsonValueKind.String||!YasbIntegration.Id(o["revision"].GetString()))return Results.BadRequest();
        bool Current(){lock(gate)return CurrentPair(generation);}
        var found=await yasb.Set(o["powerCarouselEnabled"].GetBoolean(),o["revision"].GetString()!,Current,c.RequestAborted);
        return found.Result is not null&&Current()?Results.Json(found.Result):Results.StatusCode(found.Code==200?409:found.Code);
    }
    static string? ContactId(Dictionary<string,JsonElement> body,string key)=>
        body.TryGetValue(key,out var value)&&value.ValueKind==JsonValueKind.String&&MediaSource.ValidId(value.GetString())?value.GetString():null;
    async Task<IResult> ContactEndpoint(HttpContext c,string action,string[] fields){
        if(c.Request.Path.Value!="/contacts/"+action)return Results.NotFound();
        long pairRevision,gateRevision;
        lock(gate){
            int code=Authorize(c);if(code!=200)return Results.StatusCode(code);
            if(action=="sync"&&listen.Bluetooth)return Results.StatusCode(403);
            pairRevision=pairGeneration;gateRevision=Contacts.Generation;
        }
        Private(c);
        var body=await StrictObject(c,action switch {"sync"=>65_536,"answer"=>8192,_=>512},fields,
            action switch {"close"=>["v","nonce"],"open"=>["v","nonce","syncV"],_=>null});
        if(body is null||body["v"].ValueKind!=JsonValueKind.Number||!body["v"].TryGetInt32(out int v)||v!=1||c.Connection.RemoteIpAddress is not { } peer)return Results.BadRequest();
        var lease=ContactId(body,"leaseId");var nonce=ContactId(body,"nonce");
        var request=ContactId(body,"requestId");
        if(action=="open"?nonce is null:action=="close"?lease is null&&nonce is null:lease is null)return Results.BadRequest();
        bool mode=body.ContainsKey("syncV");
        if(mode&&(body["syncV"].ValueKind!=JsonValueKind.Number||!body["syncV"].TryGetInt32(out int wire)||wire!=1))return Results.BadRequest();
        ContactRow[]? rows=null;int offset=0;bool last=false;
        if(action=="sync"&&(body["offset"].ValueKind!=JsonValueKind.Number||!body["offset"].TryGetInt32(out offset)||
            offset<0||offset>ContactBroker.SnapshotMax||body["last"].ValueKind is not (JsonValueKind.True or JsonValueKind.False)))
            return Results.BadRequest();
        if(action=="sync")last=body["last"].GetBoolean();
        if(action is "answer" or "sync"){
            if(action=="answer"&&request is null||body["rows"].ValueKind!=JsonValueKind.Array||
                body["rows"].GetArrayLength()>(action=="sync"?ContactBroker.SnapshotChunkMax:10))return Results.BadRequest();
            var found=new List<ContactRow>();
            foreach(var row in body["rows"].EnumerateArray()){
                if(row.ValueKind!=JsonValueKind.Object)return Results.BadRequest();
                string? name=null,mask=null;bool gotMask=false;
                foreach(var prop in row.EnumerateObject()){
                    if(prop.Name=="name"&&name is null&&prop.Value.ValueKind==JsonValueKind.String)name=prop.Value.GetString();
                    else if(prop.Name=="mask"&&!gotMask&&prop.Value.ValueKind is JsonValueKind.String or JsonValueKind.Null){
                        gotMask=true;mask=prop.Value.ValueKind==JsonValueKind.Null?null:prop.Value.GetString();
                    }else return Results.BadRequest();
                }
                if(!gotMask||!ContactBroker.ValidProjection(new(name!,mask)))return Results.BadRequest();
                found.Add(new(name!,mask));
            }
            rows=found.ToArray();
        }
        lock(gate){
            if(c.RequestAborted.IsCancellationRequested||!CurrentPair(pairRevision)||gateRevision!=Contacts.Generation)return Results.StatusCode(409);
            switch(action){
                case "open":
                    var opening=Contacts.Open(pairRevision,peer,nonce!,mode);
                    if(opening.Status=="busy")return Results.StatusCode(409);
                    if(opening.LeaseId is not { } id)return Results.Json(new {v=1,status=opening.Status});
                    return opening.SnapshotMode?Results.Json(new {v=1,status=opening.Status,leaseId=id,ttlMs=opening.TtlMs,syncV=1}):
                        Results.Json(new {v=1,status=opening.Status,leaseId=id,ttlMs=opening.TtlMs});
                case "poll":
                    var poll=Contacts.Poll(pairRevision,peer,lease!);
                    return poll.Accepted?Results.Json(new {v=1,query=poll.Query}):Results.StatusCode(409);
                case "answer":
                    return Contacts.Answer(pairRevision,peer,lease!,request!,rows!)?Results.Json(new {v=1,accepted=true}):Results.StatusCode(409);
                case "sync":
                    return Contacts.Sync(pairRevision,peer,lease!,offset,last,rows!)?Results.Json(new {v=1,accepted=true}):Results.StatusCode(409);
                case "close":
                    Contacts.Close(pairRevision,peer,lease,nonce);return Results.Json(new {v=1,closed=true});
                default:return Results.NotFound();
            }
        }
    }
    public FindPhoneSnapshot FindPhoneSnapshot(){
        lock(gate)return disposed||pair is null?new(false,false):findPhone.Snapshot();
    }
    public bool QueueFindPhone(bool ring,string run){
        lock(gate)return !disposed&&pair is not null&&findPhone.Queue(ring,run);
    }
    async Task<IResult> FindPhoneEndpoint(HttpContext c){
        if(c.Request.Path.Value!="/find-phone/report")return Results.NotFound();
        long revision,consent;
        lock(gate){
            int code=Authorize(c);if(code!=200)return Results.StatusCode(code);
            revision=pairGeneration;consent=findPhone.Revision;
        }
        Private(c);
        var json=await StrictObject(c,512,"run","battery","charging","ringing","audible");
        if(json is null||json["run"].ValueKind!=JsonValueKind.String||!MediaSource.ValidId(json["run"].GetString())||
           json["charging"].ValueKind is not (JsonValueKind.True or JsonValueKind.False or JsonValueKind.Null)||
           json["ringing"].ValueKind is not (JsonValueKind.True or JsonValueKind.False)||
           json["audible"].ValueKind is not (JsonValueKind.True or JsonValueKind.False))return Results.BadRequest();
        var raw=json["battery"];
        int? battery=null;
        if(raw.ValueKind!=JsonValueKind.Null){
            if(raw.ValueKind!=JsonValueKind.Number||!raw.TryGetInt32(out int percent)||percent<0||percent>100)return Results.BadRequest();
            battery=percent;
        }
        var report=new FindPhoneReport(json["run"].GetString()!,battery,json["charging"].ValueKind==JsonValueKind.Null?null:json["charging"].GetBoolean(),
            json["ringing"].GetBoolean(),json["audible"].GetBoolean());
        if(!FindPhoneRelay.Valid(report)||c.Connection.RemoteIpAddress is not { } peer)return Results.BadRequest();
        lock(gate){
            if(!CurrentPair(revision)||consent!=findPhone.Revision)return Results.StatusCode(409);
            var response=findPhone.Report(peer,report);
            if(!response.Accepted)return Results.StatusCode(409);
            return response.Command is { } command?Results.Json(new {enabled=response.Enabled,command}):Results.Json(new {enabled=response.Enabled});
        }
    }
    public PhoneNoticeSnapshot PhoneNoticeSnapshot(){
        lock(gate)return disposed||pair is null?default:phoneNotices.Snapshot();
    }
    public void WatchPhoneNotices(bool active){
        lock(gate)phoneNotices.Watch(active&&!disposed&&pair is not null);
    }
    async Task<IResult> PhoneNoticesEndpoint(HttpContext c){
        if(c.Request.Path.Value!="/phone-notices/report")return Results.NotFound();
        long pairRevision,scopeRevision;
        lock(gate){
            int code=Authorize(c);if(code!=200)return Results.StatusCode(code);
            if(listen.Bluetooth)return Results.StatusCode(403);
            pairRevision=pairGeneration;scopeRevision=phoneNotices.Revision;
        }
        Private(c);
        var json=await StrictObject(c,640,"run","app");
        if(json is null||json["run"].ValueKind!=JsonValueKind.String||
           json["app"].ValueKind is not (JsonValueKind.Null or JsonValueKind.String)||
           c.Connection.RemoteIpAddress is not { } peer)return Results.BadRequest();
        lock(gate){
            if(!CurrentPair(pairRevision)||scopeRevision!=phoneNotices.Revision)return Results.StatusCode(409);
            var watch=phoneNotices.Report(peer,json["run"].GetString()!,json["app"].ValueKind==JsonValueKind.Null?null:json["app"].GetString());
            return watch is bool show?Results.Json(new {watch=show}):Results.BadRequest();

        }
    }
    async Task<IResult> MonitorRead(HttpContext c){
        if(c.Request.Path.Value!="/monitor")return Results.NotFound();
        long revision,consent;
        lock(gate){
            int code=Authorize(c);if(code!=200)return Results.StatusCode(code);
            Private(c);revision=pairGeneration;consent=monitor.Generation;
        }
        var snapshot=await monitor.Read(c.RequestAborted);
        lock(gate){
            if(!CurrentPair(revision))return Results.StatusCode(409);
            return snapshot is null||!monitor.Enabled||consent!=monitor.Generation?Results.Json(new {enabled=false}):Results.Json(snapshot);
        }
    }
    public SftpStatus SftpSnapshot()=>sftp.Snapshot();
    public bool ConfigureSftp(long revision,IReadOnlyList<string> folders){
        lock(gate)return CurrentPair(revision)&&sftp.Configure(folders);
    }
    public bool ApproveSftp(long revision,string id,bool allow){
        lock(gate)return CurrentPair(revision)&&sftp.Approve(revision,id,allow);
    }
    IResult SftpRead(HttpContext c){
        if(c.Request.Path.Value!="/sftp")return Results.NotFound();
        lock(gate){
            int code=Authorize(c);if(code!=200)return Results.StatusCode(code);
            Private(c);
            return Results.Json(new {enabled=sftp.Route(c.Connection.RemoteIpAddress)&&sftp.Snapshot().Enabled});
        }
    }
    async Task<(int Code,long Generation,Dictionary<string,JsonElement>? Body)> SftpBody(HttpContext c,string expected,params string[] fields){
        if(c.Request.Path.Value!=expected)return (404,0,null);
        long generation;
        lock(gate){
            int code=Authorize(c);if(code!=200)return (code,0,null);
            if(!sftp.Route(c.Connection.RemoteIpAddress))return (403,0,null);
            generation=pairGeneration;
        }
        Private(c);
        var body=await StrictObject(c,512,fields);
        return (body is null?400:200,generation,body);
    }
    async Task<IResult> SftpRequest(HttpContext c){
        var call=await SftpBody(c,"/sftp/request","publicKey");
        if(call.Code!=200)return Results.StatusCode(call.Code);
        var key=call.Body!["publicKey"];
        if(key.ValueKind!=JsonValueKind.String)return Results.BadRequest();
        lock(gate){
            if(!CurrentPair(call.Generation))return Results.StatusCode(409);
            var result=sftp.Submit(call.Generation,c.Connection.RemoteIpAddress!,key.GetString()!);
            return result.Id is { } id?Results.Json(new {requestId=id}):Results.StatusCode(result.Code);
        }
    }
    async Task<IResult> SftpLeaseRequest(HttpContext c){
        var call=await SftpBody(c,"/sftp/lease","requestId");
        if(call.Code!=200)return Results.StatusCode(call.Code);
        var id=call.Body!["requestId"];
        if(id.ValueKind!=JsonValueKind.String||!MediaSource.ValidId(id.GetString()))return Results.BadRequest();
        Task<(int Code,SftpLease? Lease)> lease;
        lock(gate){
            if(!CurrentPair(call.Generation))return Results.StatusCode(409);
            lease=sftp.Lease(call.Generation,c.Connection.RemoteIpAddress!,id.GetString()!,c.RequestAborted);
        }
        var result=await lease;
        lock(gate)return CurrentPair(call.Generation)&&result.Lease is { } ready?Results.Json(ready):Results.StatusCode(result.Code==200?409:result.Code);
    }
    async Task<IResult> SftpRevoke(HttpContext c){
        var call=await SftpBody(c,"/sftp/revoke");
        if(call.Code!=200)return Results.StatusCode(call.Code);
        lock(gate)return CurrentPair(call.Generation)&&sftp.Revoke(call.Generation,c.Connection.RemoteIpAddress!)?Results.Json(new {revoked=true}):Results.StatusCode(409);
    }
    IResult ClipboardRead(HttpContext c){
        if(c.Request.Path.Value!="/clipboard")return Results.NotFound();
        lock(gate){
            int status=Authorize(c);if(status!=200)return Results.StatusCode(status);
            Private(c);
            return Transfer.TakeText() is { } text?Results.Json(text):Results.NotFound();
        }
    }
    async Task<IResult> ClipboardPush(HttpContext c){
        if(c.Request.Path.Value!="/clipboard")return Results.NotFound();
        long revision;
        lock(gate){int code=Authorize(c);if(code!=200)return Results.StatusCode(code);revision=pairGeneration;}
        Private(c);
        var obj=await StrictObject(c,200*1024,"text");
        if(obj is null||obj["text"].ValueKind!=JsonValueKind.String||
            !PeerTransfer.ValidText(obj["text"].GetString()))return Results.BadRequest();
        lock(gate)return CurrentPair(revision)&&Transfer.QueueText(obj["text"].GetString()!)?Results.Json(new{}):Results.Conflict();
    }
    IResult FilesRead(HttpContext c){
        if(c.Request.Path.Value!="/files")return Results.NotFound();
        lock(gate){
            int status=Authorize(c);if(status!=200)return Results.StatusCode(status);
            Private(c);
            return Transfer.FilesEnabled?Results.Json(Transfer.Snapshot()):Results.Conflict();
        }
    }
    async Task<IResult> FileOffer(HttpContext c){
        if(c.Request.Path.Value!="/files/offer")return Results.NotFound();
        long revision;
        lock(gate){int status=Authorize(c);if(status!=200)return Results.StatusCode(status);revision=pairGeneration;}
        Private(c);
        var obj=await StrictObject(c,2048,"name","size","sha256");
        if(obj is null||obj["name"].ValueKind!=JsonValueKind.String||obj["sha256"].ValueKind!=JsonValueKind.String||
            obj["size"].ValueKind!=JsonValueKind.Number||!obj["size"].TryGetInt64(out long size)||size<0||size>Transfer.FileMaxBytes||
            !PeerTransfer.ValidName(obj["name"].GetString())||!PeerTransfer.ValidSha(obj["sha256"].GetString()))return Results.BadRequest();
        lock(gate)return CurrentPair(revision)&&Transfer.Incoming(obj["name"].GetString()!,size,obj["sha256"].GetString()!) is { } offer?
            Results.Json(new {offer.Id,offer.Status}):Results.Conflict();
    }
    async Task<IResult> FileCancel(HttpContext c,string id){
        if(c.Request.Path.Value!="/files/cancel/"+id||!PeerTransfer.ValidId(id))return Results.NotFound();
        long revision;
        lock(gate){int status=Authorize(c);if(status!=200)return Results.StatusCode(status);revision=pairGeneration;}
        Private(c);
        if((c.Request.ContentLength is >0||c.Request.Headers.ContainsKey("Transfer-Encoding"))&&
            await StrictObject(c,32) is null)return Results.BadRequest();
        lock(gate)return CurrentPair(revision)&&Transfer.Cancel(id)?Results.Json(new{}):Results.Conflict();
    }
    async Task<IResult> FileUpload(HttpContext c,string id){
        if(c.Request.Path.Value!="/files/upload/"+id||!PeerTransfer.ValidId(id))return Results.NotFound();
        Task<int> copy;
        lock(gate){
            int status=Authorize(c);if(status!=200)return Results.StatusCode(status);
            Private(c);
            if(c.Request.ContentLength is not long length||length<0||length>Transfer.FileMaxBytes||
                !string.Equals(c.Request.ContentType,"application/octet-stream",StringComparison.OrdinalIgnoreCase))return Results.BadRequest();
            BodyLimit(c,Transfer.FileMaxBytes);
            copy=Transfer.Upload(id,length,c.Request.Body,c.RequestAborted);
        }
        int result=await copy;
        return result==200?Results.Json(new{}):Results.StatusCode(result);
    }
    async Task FileDownload(HttpContext c,string id){
        if(c.Request.Path.Value!="/files/download/"+id||!PeerTransfer.ValidId(id)){c.Response.StatusCode=404;return;}
        Task<bool> read;
        lock(gate){
            int status=Authorize(c);if(status!=200){c.Response.StatusCode=status;return;}
            Private(c);
            read=Transfer.Download(id,async (file,from,stop)=>{
                stop.ThrowIfCancellationRequested();
                c.Response.StatusCode=200;c.Response.ContentType="application/octet-stream";c.Response.ContentLength=file.Size;
                c.Response.Headers["X-Ruve-SHA256"]=file.Sha256;
                await from.CopyToAsync(c.Response.Body,65536,stop);
                await c.Response.Body.FlushAsync(stop);
            },c.RequestAborted);
        }
        try{if(!await read)c.Response.StatusCode=409;}
        catch(Exception e)when(e is IOException or OperationCanceledException or InvalidOperationException){c.Abort();}
    }
    async Task<IResult> PresentationRead(HttpContext c)
    {
        if(c.Request.Path.Value!="/presentation")return Results.NotFound();
        Task<PresentationSnapshot> snapshot;
        lock(gate){
            int status=Authorize(c);
            if(status!=200)return Results.StatusCode(status);
            snapshot=presentation.Read(c.RequestAborted);
        }
        c.Response.Headers.CacheControl="private, no-store";
        return Results.Json(await snapshot);
    }
    async Task<IResult> PresentationMove(HttpContext c)
    {
        if(c.Request.Path.Value!="/presentation")return Results.NotFound();
        int status=Authorize(c);
        if(status!=200)return Results.StatusCode(status);
        c.Response.Headers.CacheControl="private, no-store";
        string? action=null,token=null;
        try{
            if(!c.Request.HasJsonContentType())return Results.BadRequest();
            using var doc=await JsonDocument.ParseAsync(c.Request.Body,cancellationToken:c.RequestAborted);
            if(doc.RootElement.ValueKind!=JsonValueKind.Object)return Results.BadRequest();
            int fields=0;
            foreach(var property in doc.RootElement.EnumerateObject()){
                fields++;
                if(property.Value.ValueKind!=JsonValueKind.String)return Results.BadRequest();
                if(property.Name=="action"&&action is null)action=property.Value.GetString();
                else if(property.Name=="token"&&token is null)token=property.Value.GetString();
                else return Results.BadRequest();
            }
            if(fields!=2||!PresentationAccess.Valid(action,token))return Results.BadRequest();
        }catch(Exception x)when(x is JsonException or InvalidOperationException or Microsoft.AspNetCore.Http.BadHttpRequestException){return Results.BadRequest();}
        return await presentation.Move(action!,token!,c.RequestAborted)?Results.Json(new {ok=true}):Results.StatusCode(409);
    }
    async Task<IResult> WallpaperEndpoint(HttpContext c)
    {
        if(!string.Equals(c.Request.Path.Value,"/wallpaper",StringComparison.Ordinal))return Results.NotFound();
        long revision;
        lock(gate){
            int status=Authorize(c);
            if(status!=200)return Results.StatusCode(status);
            if(!shareWallpaper||wallpaper is null)return Results.NotFound();
            revision=wallpaperRevision;
        }
        var image=await wallpaper.Read();
        lock(gate){
            if(disposed||!shareWallpaper||revision!=wallpaperRevision||image is null||
                image.Id is not { Length:64 }||!image.Id.All(char.IsAsciiHexDigit)||image.Jpeg.Length is <4 or >WallpaperMaxBytes)
                return Results.NotFound();
            string etag=char.ToString('"')+image.Id+char.ToString('"');
            c.Response.Headers.ETag=etag;
            c.Response.Headers.CacheControl="private, no-store";
            if(string.Equals(c.Request.Headers.IfNoneMatch.ToString(),etag,StringComparison.Ordinal))
                return Results.StatusCode(StatusCodes.Status304NotModified);
            return Results.Bytes(image.Jpeg,"image/jpeg");
        }
    }
    IResult ArtworkEndpoint(HttpContext c,string id)
    {
        int status=Authorize(c);
        if(status!=200)return Results.StatusCode(status);
        var art=media.CurrentArtwork();
        if(id.Length!=64||art is null||!string.Equals(art.Id,id,StringComparison.Ordinal)||art.Jpeg.Length>250000)
            return Results.NotFound();
        return Results.Bytes(art.Jpeg,"image/jpeg");
    }
    async Task<IResult> ActionEndpoint(HttpContext c)
    {
        ActionRequest? b;
        // Read a bounded body, then authorize and serialize hardware requests with revocation.
        try{b=await c.Request.ReadFromJsonAsync<ActionRequest>(c.RequestAborted);}
        catch(Exception x)when(x is JsonException or InvalidOperationException or Microsoft.AspNetCore.Http.BadHttpRequestException){return Results.BadRequest();}
        await operations.WaitAsync(c.RequestAborted);
        try{
            int status=Authorize(c);
            if(status!=200)return Results.StatusCode(status);
            if(b is null||!Valid(b))return Results.BadRequest();
            bool done=await (b.Action=="source"?media.SelectSource(b.SourceId):
                b.Track is null?media.Apply(b.Action!,b.Value):media.ApplyGuarded(b));
            return done?Results.Json(new{ok=true}):Results.StatusCode(409);
        }catch(InvalidOperationException){return Results.StatusCode(503);}
        finally{operations.Release();}
    }
    public static bool Valid(ActionRequest b)=>b.Action switch{
       "source"=>b.Track is null&&b.Value is null&&(b.SourceId is null||MediaSource.ValidId(b.SourceId)),
       "shuffle"=>TrackValid(b.Track)&&MediaSource.ValidId(b.SourceId)&&b.Value is 0 or 1,
       "repeat"=>TrackValid(b.Track)&&MediaSource.ValidId(b.SourceId)&&b.Value is >=0 and <=2,
       "seek"=>TrackValid(b.Track)&&(b.SourceId is null||MediaSource.ValidId(b.SourceId))&&b.Value is >=0 and <=86_400_000,
       "play" or "pause" or "stop" or "next" or "previous" or "play-pause" when b.Track is not null=>
            TrackValid(b.Track)&&(b.SourceId is null||MediaSource.ValidId(b.SourceId))&&b.Value is null,
       _ when b.Track is not null||b.SourceId is not null=>false,
       "volume"=>b.Value is >=0 and <=100,
       "mute"=>b.Value is 0 or 1,
       "play-pause" or "next" or "previous" or "display-off"=>b.Value is null,
       _=>false
    };
    static bool TrackValid(string? track)=>track is {Length:64}&&track.All(Uri.IsHexDigit);
    public async ValueTask DisposeAsync()
    {
        lock(gate){disposed=true;ShareWallpaper(false);EnablePresentation(false);yasb.Enable(false);Transfer.Dispose();sftp.Dispose();monitor.Enable(false);findPhone.Enable(false);Contacts.Enable(false);phoneNotices.Enable(false);phoneNotices.Watch(false);pairGeneration++;pairing=null;}
        Phone.Clear();
        if(app is not null){
            using var stop=new CancellationTokenSource(TimeSpan.FromSeconds(5));
            try{await app.StopAsync(stop.Token);}catch(OperationCanceledException){}
            await app.DisposeAsync();
            app=null;
        }
    }
}
