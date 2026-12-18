using System.Net;
using System.Security.Cryptography;
using Ruve.Media;

static class SftpFixtures{
    public static async Task Run(){
        void Check(bool ok,string name){if(!ok)throw new Exception("SFTP "+name);Console.WriteLine("PASS SFTP "+name);}
        var clock=new Clock();
        var service=new Host();
        var bind=IPAddress.Parse("192.168.55.5");var peer=IPAddress.Parse("192.168.55.42");
        var other=IPAddress.Parse("192.168.55.43");
        using var s=new SftpAccess(service,new(bind,24,"fixture"),clock);
        string key=Public(),second=Public();
        Check(SftpAccess.ValidKey(key,out var pin)&&pin.StartsWith("SHA256:"),"Android-compatible P256 public key");
        Check(!SftpAccess.ValidKey(key+" comment",out _)&&!SftpAccess.ValidKey("ssh-ed25519 nonsense",out _)&&!SftpAccess.ValidKey(key[..^2]+"!=",out _),"reject extra fields and malformed/wrong types");
        Check(!s.Route(IPAddress.Parse("8.8.8.8"))&&!s.Route(bind)&&!s.Route(IPAddress.Parse("192.168.56.4")),"only selected subnet and no local source");
        Check(s.Submit(1,peer,key).Code==403&&!s.Snapshot().Enabled,"off by default");
        Check(!s.Configure([@"C:\fixture\share",@"c:\fixture\SHARE"])&&
            !s.Configure(["1","2","3","4","5"]),"dedupe case-insensitively and cap four local folders");
        Check(s.Configure([@"C:\fixture\share",@"D:\fixture\other"]),"local picker grants two folders");
        var request=s.Submit(1,peer,key);
        Check(request is {Code:200,Id:not null}&&request.Id==s.Submit(1,peer,key).Id&&s.Submit(1,other,key).Code==409&&s.Submit(1,peer,second).Code==409,"single scoped idempotent request");
        Check(s.Snapshot().Pending?.Fingerprint==pin && service.Calls==0,"fingerprint visible without spawning");
        var id=request.Id!;
        Check((await s.Lease(1,peer,id,default)).Code==409&&!s.Approve(2,id,true),"pending approval and stale windows generation");
        Check(s.Approve(1,id,true)&&s.Snapshot().Active,"local consent");
        Check((await s.Lease(1,other,id,default)).Code==409&&(await s.Lease(2,peer,id,default)).Code==409,"peer and pairing generation both bound");
        var lease=await s.Lease(1,peer,id,default);
        Check(lease is {Code:200,Lease:{Host:"192.168.55.5",Username:"ruvemedia",Port:47762}}&&
            lease.Lease.ExpiresUnixMs==clock.GetUtcNow().AddMinutes(10).ToUnixTimeMilliseconds()&&service.Folder==@"C:\fixture\share","fixed exact host/port and bounded lease");
        Check((await s.Lease(1,peer,id,default)).Code==200&&service.Calls==1,"poll preserves one running child");
        Check(s.Revoke(1,other)&&service.Child.Alive,"other scoped peer cannot revoke");
        Check(service.Roots.SequenceEqual(new[]{@"C:\fixture\share",@"D:\fixture\other"}),"worker receives ordered multiple pinned paths");
        Check(s.Configure([@"C:\fixture\share",@"E:\fixture\moved"])&&!service.Child.Alive&&
            (await s.Lease(1,peer,id,default)).Code==409,"folder change revokes previous session atomically");
        id=s.Submit(1,peer,key).Id!;s.Approve(1,id,true);await s.Lease(1,peer,id,default);
        Check(s.Revoke(1,peer)&&!service.Child.Alive&&(await s.Lease(1,peer,id,default)).Code==409,"explicit revoke destroys child and token");
        id=s.Submit(1,peer,key).Id!;
        clock.Offset=TimeSpan.FromMinutes(2);
        Check(!s.Approve(1,id,true),"stale unapplied approval");
        id=s.Submit(1,peer,key).Id!;
        Check(s.Approve(1,id,false)&&s.Snapshot().Pending is null,"local reject");
        id=s.Submit(1,peer,key).Id!;s.Approve(1,id,true);
        service.Wait=true;
        var waiting=s.Lease(1,peer,id,default);
        Check((await s.Lease(1,peer,id,default)).Code==409,"single child attempt while starting");
        s.Reset();
        Check((await waiting).Code==503&&!s.Snapshot().Enabled,"disable cancels in-flight start");
        service.Wait=false;s.Configure([@"C:\fixture\share"]);
        id=s.Submit(2,peer,key).Id!;s.Approve(2,id,true);await s.Lease(2,peer,id,default);
        clock.Offset=TimeSpan.FromMinutes(13);
        Check(!s.Snapshot().Active&&!service.Child.Alive,"expire without reuse");
        using var tail=new SftpAccess(service,new(IPAddress.Parse("100.90.1.2"),10,"fixture",true),clock);
        Check(tail.Route(IPAddress.Parse("100.80.1.2"))&&!tail.Route(peer),"only Tailnet peers on explicit Tailnet route");
        using var bt=new SftpAccess(service,new(IPAddress.Loopback,8,"Bluetooth",false,true),clock);
        Check(!bt.Supported&&!bt.Configure([@"C:\fixture\share"])&&!bt.Route(IPAddress.Loopback),"BT never starts SFTP");
    }
    static string Public(){
        using var ec=ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var q=ec.ExportParameters(false).Q;
        return "ecdsa-sha2-nistp256 "+Convert.ToBase64String([0,0,0,19,.."ecdsa-sha2-nistp256"u8,0,0,0,8,.."nistp256"u8,0,0,0,65,4,..q.X!,..q.Y!]);
    }
    sealed class Clock:TimeProvider{
        readonly DateTimeOffset start=DateTimeOffset.UtcNow;
        public TimeSpan Offset;
        public override DateTimeOffset GetUtcNow()=>start+Offset;
    }
    sealed class End:ISftpEndpoint {
        public string HostKeySha256=>"SHA256:synthetic";
        public bool Alive {get;private set;}=true;
        public void Dispose()=>Alive=false;
    }
    sealed class Host:ISftpHost{
        public bool Supported=>true;
        public int Calls;
        public End Child=new();
        public string? Folder;
        public string[] Roots=[];
        public bool Wait;
        public void ValidateFolder(string folder){}
        public async Task<ISftpEndpoint> Start(IPAddress bind,IPAddress peer,IReadOnlyList<string> folders,string publicKey,DateTimeOffset expires,CancellationToken stop){
            Calls++;Folder=folders[0];Roots=folders.ToArray();
            if(Wait)await Task.Delay(Timeout.Infinite,stop);
            Child=new();return Child;
        }
    }
}

