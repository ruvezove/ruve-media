using System.Buffers.Binary;
using System.Net;
using System.Security.Cryptography;

namespace Ruve.Media;

public sealed record SftpLease(string Host,int Port,string HostKeySha256,string Username,long ExpiresUnixMs);
public sealed record SftpPending(string RequestId,string Peer,string Fingerprint);
public sealed record SftpStatus(bool Supported,bool Enabled,IReadOnlyList<string> Folders,SftpPending? Pending,bool Active);
public interface ISftpEndpoint:IDisposable { string HostKeySha256 {get;} bool Alive {get;} }
public interface ISftpHost {
    bool Supported {get;}
    void ValidateFolder(string folder);
    Task<ISftpEndpoint> Start(IPAddress bind,IPAddress peer,IReadOnlyList<string> folders,string publicKey,DateTimeOffset expires,CancellationToken stop);
}

public sealed class SftpAccess(ISftpHost? host,ListenChoice listen,TimeProvider clock):IDisposable
{
    sealed record Request(string Id,long Pair,IPAddress Peer,string Key,string Fingerprint,DateTimeOffset Expiry);
    readonly object gate=new();
    Request? pending,approved;
    ISftpEndpoint? process;
    CancellationTokenSource? launch;
    ITimer? timer;
    string[] folders=[];
    bool dead;
    public bool Route(IPAddress? peer)=>
        !listen.Bluetooth && peer is not null && !peer.Equals(listen.Address) &&
        (listen.Tailnet?ListenChoice.IsTailnet(listen.Address)&&ListenChoice.IsTailnet(peer):ListenChoice.IsPrivate(listen.Address)&&ListenChoice.IsPrivate(peer))&&listen.Allows(peer);
    public bool Supported=>host?.Supported==true&&!listen.Bluetooth&&(listen.Tailnet?ListenChoice.IsTailnet(listen.Address):ListenChoice.IsPrivate(listen.Address));
    void Stop(){
        timer?.Dispose();timer=null;
        launch?.Cancel();launch=null;
        process?.Dispose();process=null;approved=null;pending=null;
    }
    void Prune(){
        if(pending is { } p&&p.Expiry<=clock.GetUtcNow())pending=null;
        if(approved is { } a&&(a.Expiry<=clock.GetUtcNow()||process is {Alive:false}))Stop();
    }
    public void Reset(){lock(gate){folders=[];Stop();}}
    public void Dispose(){lock(gate){dead=true;folders=[];Stop();}}
    public SftpStatus Snapshot(){
        lock(gate){
            Prune();
            return new(!dead&&Supported,folders.Length!=0,folders.ToArray(),pending is { } p?new(p.Id,p.Peer.ToString(),p.Fingerprint):null,approved!=null);
        }
    }
    public bool Configure(IReadOnlyList<string> selected){
        if(selected.Count>4)return false;
        var copy=selected.ToArray();
        if(copy.Any(string.IsNullOrWhiteSpace)||copy.Distinct(StringComparer.OrdinalIgnoreCase).Count()!=copy.Length)return false;
        if(copy.Length!=0){
            if(!Supported)return false;
            try{foreach(var item in copy)host!.ValidateFolder(item);}
            catch(Exception e)when(e is IOException or UnauthorizedAccessException or ArgumentException or System.ComponentModel.Win32Exception){return false;}
        }
        lock(gate){
            if(dead)return false;
            if(!folders.SequenceEqual(copy,StringComparer.OrdinalIgnoreCase)){Stop();folders=copy;}
            return true;
        }
    }
    public (int Code,string? Id) Submit(long pair,IPAddress peer,string key){
        if(!Route(peer))return (403,null);
        if(!ValidKey(key,out var fingerprint))return (400,null);
        lock(gate){
            Prune();
            if(dead||folders.Length==0)return (403,null);
            if((approved??pending) is { } prior)
                return prior.Pair==pair&&prior.Peer.Equals(peer)&&prior.Key==key?(200,prior.Id):(409,null);
            pending=new(Guid.NewGuid().ToString("N"),pair,peer,key,fingerprint,clock.GetUtcNow().AddMinutes(2));
            return (200,pending.Id);
        }
    }
    public bool Approve(long pair,string id,bool allow){
        lock(gate){
            Prune();
            if(dead||folders.Length==0||pending is not { } p||p.Id!=id||p.Pair!=pair)return false;
            pending=null;
            if(allow){
                var entry=p with {Expiry=clock.GetUtcNow().AddMinutes(10)};
                approved=entry;
                timer=clock.CreateTimer(_=>{lock(gate)if(ReferenceEquals(approved,entry))Stop();},null,TimeSpan.FromMinutes(10),Timeout.InfiniteTimeSpan);
            }
            return true;
        }
    }
    public async Task<(int Code,SftpLease? Lease)> Lease(long pair,IPAddress peer,string id,CancellationToken abort){
        Request request;
        string[] shared;
        CancellationTokenSource start;
        lock(gate){
            Prune();
            if(dead||folders.Length==0||!Route(peer))return (403,null);
            if(approved is not { } entry||entry.Id!=id||!entry.Peer.Equals(peer)||entry.Pair!=pair)return (409,null);
            if(process is { } live)return (200,Describe(entry,live));
            if(launch is not null)return (409,null);
            request=entry;shared=folders;
            launch=start=CancellationTokenSource.CreateLinkedTokenSource(abort);
        }
        ISftpEndpoint started;
        try{started=await host!.Start(listen.Address,peer,shared,request.Key,request.Expiry,start.Token);}
        catch(Exception e)when(e is IOException or UnauthorizedAccessException or InvalidOperationException or OperationCanceledException or System.ComponentModel.Win32Exception or CryptographicException){lock(gate){if(ReferenceEquals(launch,start))launch=null;start.Dispose();}return (503,null);}
        lock(gate){
            if(ReferenceEquals(launch,start))launch=null;
            start.Dispose();Prune();
            if(dead||!ReferenceEquals(approved,request)||process!=null||!started.Alive){
                started.Dispose();return (409,null);
            }
            process=started;return (200,Describe(request,started));
        }
    }
    SftpLease Describe(Request r,ISftpEndpoint live)=>new(listen.Address.ToString(),47762,live.HostKeySha256,"ruvemedia",r.Expiry.ToUnixTimeMilliseconds());
    public bool Revoke(long pair,IPAddress peer){
        lock(gate){
            if(dead||!Route(peer))return false;
            if((approved??pending) is { } p&&p.Pair==pair&&p.Peer.Equals(peer))Stop();
            return true;
        }
    }
    public static bool ValidKey(string? key,out string fingerprint){
        fingerprint="";
        const string kind="ecdsa-sha2-nistp256";
        const int prefix=20;
        if(key is null||key.Length!=160||!key.StartsWith(kind+" ",StringComparison.Ordinal))return false;
        Span<byte> blob=stackalloc byte[104];
        if(!Convert.TryFromBase64String(key[prefix..],blob,out var written)||written!=104||
           BinaryPrimitives.ReadUInt32BigEndian(blob[..4])!=19||!blob.Slice(4,19).SequenceEqual("ecdsa-sha2-nistp256"u8)||
           BinaryPrimitives.ReadUInt32BigEndian(blob.Slice(23,4))!=8||!blob.Slice(27,8).SequenceEqual("nistp256"u8)||
           BinaryPrimitives.ReadUInt32BigEndian(blob.Slice(35,4))!=65||blob[39]!=4||
           Convert.ToBase64String(blob)!=key[prefix..])return false;
        try{using var point=ECDsa.Create(new ECParameters{Curve=ECCurve.NamedCurves.nistP256,Q=new ECPoint{X=blob.Slice(40,32).ToArray(),Y=blob.Slice(72,32).ToArray()}});}
        catch(CryptographicException){return false;}
        fingerprint="SHA256:"+Convert.ToBase64String(SHA256.HashData(blob)).TrimEnd('=');
        return true;
    }
}
