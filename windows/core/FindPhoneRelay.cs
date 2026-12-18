using System.Net;

namespace Ruve.Media;

public sealed record FindPhoneReport(string Run,int? Battery,bool? Charging,bool Ringing,bool Audible);
public sealed record FindPhoneCommand(string Action,string Id,string Run);
public sealed record FindPhoneSnapshot(bool Enabled,bool Fresh,DateTimeOffset? LastSeen=null,int? Battery=null,bool? Charging=null,bool? Ringing=null,bool? Audible=null,
    bool CanRing=false,bool CanStop=false,string? Run=null);
public sealed class FindPhoneRelay(TimeProvider clock)
{
    readonly object gate=new();
    readonly HashSet<string> retired=new(StringComparer.Ordinal);
    bool enabled;
    long revision;
    FindPhoneReport? latest;
    IPAddress? peer;
    long lastReport;
    DateTimeOffset lastSeen;
    long? lastStart;
    long? dispatchedStart;
    (FindPhoneCommand Command,long AgeFrom)? queued;
    public long Revision{get{lock(gate)return revision;}}
    public bool Enabled{get{lock(gate)return enabled;}}
    public void Enable(bool value){
        lock(gate){
            if(enabled==value)return;
            enabled=value;revision++;latest=null;peer=null;queued=null;dispatchedStart=null;retired.Clear();
        }
    }
    bool Fresh(long now)=>latest is not null&&clock.GetElapsedTime(lastReport,now)<=TimeSpan.FromSeconds(4);
    bool Pending(long now)=>dispatchedStart is { } start&&clock.GetElapsedTime(start,now)<=TimeSpan.FromSeconds(5);
    bool Ready(long now)=>(lastStart is null||clock.GetElapsedTime(lastStart.Value,now)>=TimeSpan.FromSeconds(60));
    public static bool Valid(FindPhoneReport report)=>MediaSource.ValidId(report.Run)&&(report.Battery is null or >=0 and <=100);

    public (bool Enabled,bool Accepted,FindPhoneCommand? Command) Report(IPAddress remote,FindPhoneReport report){
        if(!Valid(report))return (false,false,null);
        lock(gate){
            if(!enabled)return (false,true,null);
            long now=clock.GetTimestamp();
            if(latest is { } last){
                if(last.Run==report.Run){
                    if(!remote.Equals(peer))return (true,false,null);
                    if(!Fresh(now)){queued=null;dispatchedStart=null;}
                }else{
                    if(retired.Count>=512||retired.Contains(report.Run))return (true,false,null);
                    retired.Add(last.Run);queued=null;dispatchedStart=null;
                }
            }
            latest=report;peer=remote;lastReport=now;lastSeen=clock.GetUtcNow();
            if(report.Ringing)dispatchedStart=null;
            if(queued is not { } waiting)return (true,true,null);
            queued=null;
            var command=waiting.Command;
            if(command.Run!=report.Run||clock.GetElapsedTime(waiting.AgeFrom,now)>TimeSpan.FromSeconds(5))return (true,true,null);
            if(command.Action=="find-phone"){
                if(report.Ringing||!report.Audible)return (true,true,null);
                dispatchedStart=now;
            }
            return (true,true,command);
        }
    }
    public FindPhoneSnapshot Snapshot(){
        lock(gate){
            if(!enabled)return new(false,false);
            long now=clock.GetTimestamp();
            if(!Fresh(now))return new(true,false,latest is null?null:lastSeen);
            return new(true,true,lastSeen,latest!.Battery,latest.Charging,latest.Ringing,latest.Audible,
                latest.Audible&&!latest.Ringing&&queued is null&&Ready(now),
                latest.Ringing||queued is not null||Pending(now),latest.Run);
        }
    }
    public bool Queue(bool ring,string run){
        lock(gate){
            long now=clock.GetTimestamp();
            if(!enabled||!Fresh(now)||latest!.Run!=run)return false;
            var current=latest!;
            if(ring){
                if(!current.Audible||current.Ringing||queued is not null||!Ready(now))return false;
                lastStart=now;
                queued=(new("find-phone",Guid.NewGuid().ToString("N"),current.Run),now);
                return true;
            }
            if(queued is { } pair){
                if(pair.Command.Action=="find-phone"){
                    queued=null;
                    if(!current.Ringing&&!Pending(now))return true;
                }else return false;
            }
            if(!current.Ringing&&!Pending(now))return false;
            queued=(new("find-phone-stop",Guid.NewGuid().ToString("N"),current.Run),now);
            return true;
        }
    }
}

