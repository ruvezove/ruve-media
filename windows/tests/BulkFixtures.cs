using System.Net;
using System.Reflection;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using Ruve.Media;

static class BulkFixtures
{
    public static async Task Run(){
        static void Check(bool yes,string title){if(!yes)throw new Exception(title);Console.WriteLine("PASS BULK "+title);}
        var address=IPAddress.Parse("192.168.4.30");var client=IPAddress.Parse("192.168.4.35");
        using var cert=RemoteServer.CreateCertificate(address);
        var peer=new Pair("Fixture phone",new string('a',64));
        var route=new ListenChoice(address,24,"Synthetic LAN");
        var media=new Fake();
        var wallpaper=new FakeWallpaper();
        var observer=new MonitorSourceFixture();
        var helper=new Host();
        var yasb=new Yasb();
        await using var bridge=new RemoteServer(route,0,cert,media,peer,_=>Task.FromResult(false),_=>Task.CompletedTask,wallpaper:wallpaper,
            presentationProvider:new Presenter(),yasbLocal:yasb,sftpHost:helper,monitorSource:observer);
        var plan=bridge.BulkPermissions()!;
        Check(plan.Peer=="Fixture phone"&&plan.Pending==(BulkPermission.Presentation|BulkPermission.Wallpaper|BulkPermission.Clipboard|BulkPermission.Files|BulkPermission.Yasb|
            BulkPermission.Monitor|BulkPermission.FindPhone|BulkPermission.Contacts|BulkPermission.Notices),"exact preview allowlist and current pair");
        Check(bridge.EnableBulk(plan,false)==BulkPermissionResult.Cancelled&&bridge.BulkPermissions()!.Enabled==BulkPermission.None&&yasb.Armed==0,
            "cancel does not grant, load a provider, or arm integration");
        await using var another=new RemoteServer(route,0,cert,media,peer,_=>Task.FromResult(false),_=>Task.CompletedTask,wallpaper:wallpaper,
            presentationProvider:new Presenter(),yasbLocal:yasb,sftpHost:helper,monitorSource:observer);
        Check(another.EnableBulk(plan,true)==BulkPermissionResult.Stale,"same pair name/revision cannot transfer a preview across bridge instances");
        Check(bridge.EnableBulk(plan,true)==BulkPermissionResult.Applied&&!bridge.SftpSnapshot().Enabled&&helper.Created==0,
            "SFTP off unchanged, no helper or listener");
        var ready=bridge.PermissionSnapshot();
        Check(ready.Presentation&&ready.Wallpaper&&ready.Clipboard&&ready.Files&&ready.YasbEnabled&&ready.MonitorEnabled&&ready.FindPhoneEnabled&&ready.ContactsEnabled&&ready.PhoneNoticesEnabled,
            "only supported named readiness flags enabled");
        Check(media.Calls.Count==0&&wallpaper.Reads==0&&observer.Calls==0&&yasb.Writes==0&&!bridge.FindPhoneSnapshot().Fresh&&!bridge.Contacts.State().Ready&&
            !bridge.PhoneNoticeSnapshot().Watching,"no media action, wallpaper sample, OS read, contact lease, phone sound or notice watcher");
        Check(bridge.EnableBulk(plan,true)==BulkPermissionResult.Unchanged&&yasb.Armed==0,"repeat is idempotent");
        Check(bridge.ConfigureSftp(ready.Revision,[@"C:\fixture"]), "separate manually approved folder");
        var storage=(SftpAccess)typeof(RemoteServer).GetField("sftp",BindingFlags.NonPublic|BindingFlags.Instance)!.GetValue(bridge)!;
        string ssh=Public();
        var req=storage.Submit(ready.Revision,client,ssh);
        Check(req.Id is not null&&bridge.ApproveSftp(ready.Revision,req.Id,true),"synthetic prepared lease");
        var started=await storage.Lease(ready.Revision,client,req.Id!,default);
        Check(started is {Code:200,Lease:not null}&&helper.Created==1,"exactly one synthetic SFTP child");
        bridge.ApplyPermissions(ready.Revision,true,true,true,true,true,true,true,false,true);
        var partial=bridge.BulkPermissions()!;
        Check(partial.Pending==BulkPermission.Contacts&&bridge.EnableBulk(partial,true)==BulkPermissionResult.Applied&&helper.Created==1&&
            bridge.SftpSnapshot().Folders.SequenceEqual(new[]{@"C:\fixture"})&&bridge.SftpSnapshot().Active&&helper.Child.Alive&&
            (await storage.Lease(ready.Revision,client,req.Id!,default)).Lease==started.Lease,"SFTP ON keeps exact folders, lease and existing process only");
        await bridge.Forget();
        Check(bridge.EnableBulk(partial,true)==BulkPermissionResult.Stale&&bridge.BulkPermissions() is null,"revoked pairing rejects stale preview");
        await using var bt=new RemoteServer(new(IPAddress.Loopback,8,"fixture Bluetooth",false,true),0,cert,media,peer,_=>Task.FromResult(false),_=>Task.CompletedTask);
        Check(bt.BulkPermissions()?.Available==(BulkPermission.Clipboard|BulkPermission.Files|BulkPermission.FindPhone),
            "Bluetooth excludes Contacts and notification routes unsupported by Android");
        var limited=bt.BulkPermissions()!;Check(bt.EnableBulk(limited,true)==BulkPermissionResult.Applied&&!bt.SftpSnapshot().Enabled,"supported subset without configuring SFTP");
        static string Public(){
            using var ec=ECDsa.Create(ECCurve.NamedCurves.nistP256);var q=ec.ExportParameters(false).Q;
            return "ecdsa-sha2-nistp256 "+Convert.ToBase64String([0,0,0,19,.."ecdsa-sha2-nistp256"u8,0,0,0,8,.."nistp256"u8,0,0,0,65,4,..q.X!,..q.Y!]);
        }
    }
    sealed class Host:ISftpHost {
        public bool Supported=>true;
        public int Created;
        public End Child=new();
        public void ValidateFolder(string s){}
        public Task<ISftpEndpoint> Start(IPAddress bind,IPAddress peer,IReadOnlyList<string> folders,string key,DateTimeOffset end,CancellationToken ct){
            Created++;return Task.FromResult<ISftpEndpoint>(Child);
        }
    }
    sealed class End:ISftpEndpoint{
        public string HostKeySha256=>"SHA256:fixture";
        public bool Alive{get;private set;}=true;
        public void Dispose()=>Alive=false;
    }
    sealed class Presenter:IPresentationProvider{
        public bool Supported=>true;
        public bool TryMove(string identity,string action,Func<bool> stillAuthorized)=>throw new InvalidOperationException("bulk must never act");
        public PresentationProbe Probe()=>throw new InvalidOperationException("bulk must never inspect a presentation");
    }
    sealed class Yasb:IYasbLocal{
        public int Armed,Writes;
        public bool Arm(){Armed++;return true;}
        public string? Read(string field)=>field=="powerCarouselState"?$"{{\"v\":1,\"instance\":\"{new string('a',32)}\",\"effective\":false,\"heartbeatUnixMs\":{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()},\"generation\":1}}":null;
        public bool WriteRequest(string text){Writes++;return false;}
        public void ClearIf(string text){}
    }
}

