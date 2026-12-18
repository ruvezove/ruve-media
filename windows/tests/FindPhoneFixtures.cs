using System.Net;
using Ruve.Media;

static class FindPhoneFixtures{
    public static void Run(){
        static void Check(bool value,string title){if(!value)throw new Exception(title);Console.WriteLine("PASS FIND "+title);}
        var clock=new Clock();
        var r=new FindPhoneRelay(clock);
        var ip=IPAddress.Parse("192.168.9.18");var other=IPAddress.Parse("192.168.9.19");
        string run1=new('a',32),run2=new('b',32);
        var silent=new FindPhoneReport(run1,84,false,false,true);
        Check(r.Report(ip,silent) is {Enabled:false,Accepted:true,Command:null}&&r.Snapshot().LastSeen==null&&!r.Queue(true,run1),
            "disabled receives no retained status");
        r.Enable(true);
        Check(!r.Snapshot().Fresh&&!r.Queue(true,run1),"no status or start before first report");
        r.Report(ip,silent with {Audible=false});
        Check(!r.Snapshot().CanRing&&!r.Queue(true,run1),"ring disabled by Android audio policy");
        r.Report(ip,silent);
        Check(r.Snapshot() is {Fresh:true,Battery:84,Charging:false,CanRing:true}&&r.Queue(true,run1)&&!r.Queue(true,run1),
            "one user queued request and no duplicate start");
        Check(r.Report(other,silent) is {Accepted:false,Command:null},"known run cannot move to another peer");
        var issued=r.Report(ip,silent).Command;
        Check(issued is {Action:"find-phone"}&&issued.Run==run1&&MediaSource.ValidId(issued.Id)&&r.Report(ip,silent).Command is null,
            "only the next authorized report gets the same run id");
        Check(r.Queue(false,run1)&&r.Report(ip,silent).Command?.Action=="find-phone-stop","stop available before audible ack");
        var audible=silent with{Ringing=true,Audible=true};
        r.Report(ip,audible);
        Check(r.Snapshot() is {Ringing:true,Audible:true,CanRing:false,CanStop:true}&&r.Queue(false,run1)&&!r.Queue(false,run1),
            "actual reported sound, one queued stop");
        Check(r.Report(other,silent with{Run=run2}).Command is null&&!r.Queue(false,run1)&&!r.Report(ip,silent).Accepted,
            "route/run switch invalidates pending and tombstones old runs");
        Check(!r.Queue(true,run2),"cooldown survives new run");
        clock.Go(61);
        Check(!r.Snapshot().Fresh&&!r.Queue(true,run2),"stale report blocks local commands");
        r.Report(other,silent with{Run=run2});Check(r.Queue(true,run2),"explicit new start after sixty seconds");
        clock.Go(5);
        Check(r.Report(other,silent with{Run=run2}).Command is null,"queue cancelled when no fresh report");
        clock.Go(61);
        r.Report(other,silent with {Run=run2});
        Check(r.Queue(true,run2)&&r.Report(other,silent with{Run=run2,Audible=false}).Command is null,
            "policy changed after local queue; suppress start on report delivery");
        r.Report(other,silent with{Run=run2,Audible=false,Ringing=true});
        Check(r.Snapshot().CanStop&&r.Queue(false,run2)&&r.Report(other,silent with{Run=run2,Audible=false,Ringing=true}).Command?.Action=="find-phone-stop",
            "stop remains available even when audio policy no longer permits a start");
        var known=r.Snapshot().LastSeen;
        r.Enable(false);
        Check(known!=null&&r.Snapshot().LastSeen is null&&r.Report(other,silent with{Run=run2}).Command is null,
            "opt-out clears state and all commands");
    }
    sealed class Clock:TimeProvider{
        readonly DateTimeOffset baseTime=DateTimeOffset.UtcNow;
        long ticks;
        public override long TimestampFrequency=>TimeSpan.TicksPerSecond;
        public override long GetTimestamp()=>ticks;
        public override DateTimeOffset GetUtcNow()=>baseTime.AddTicks(ticks);
        public void Go(int seconds)=>ticks+=seconds*TimeSpan.TicksPerSecond;
    }
}

