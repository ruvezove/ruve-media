namespace Ruve.Media;

public sealed record PhoneState(string Session,string? Title,string? Artist,string Playback,int Actions,string? SourceId=null);
public sealed record PhoneReport(PhoneState? State,bool? Sharing=null,MediaSource[]? Sources=null,string? SourceMode=null,string? SelectedSourceId=null);
public sealed record PhoneCommand(string Id,string Session,string Action,string? SourceId=null);
public enum PhoneAvailability { Awaiting, Active, Empty, Disabled, Expired }
public readonly record struct PhonePanelStatus(PhoneAvailability Availability,PhoneState? Media=null,
    IReadOnlyList<MediaSource>? Sources=null,string? SourceMode=null,string? SelectedSourceId=null);

public sealed class PhoneRelay(TimeProvider? time = null)
{
    const string EmptySession="00000000-0000-0000-0000-000000000000";
    readonly TimeProvider clock=time??TimeProvider.System;
    readonly object gate=new();
    PhoneState? state;
    PhoneCommand? queued;
    MediaSource[]? sources;
    string? mode,selection;
    bool? sharing;
    DateTimeOffset? received;
    DateTimeOffset issued;
    static int Bit(string action)=>action switch{"play"=>1,"pause"=>2,"previous"=>4,"next"=>8,"stop"=>16,_=>0};
    static bool TextValid(string? s)=>s is null||s.Length<=160&&!s.Any(char.IsControl);
    public static bool Valid(PhoneReport report){
        if(report.Sources is not { } list){
            if(report.SelectedSourceId is not null||report.SourceMode is not null||report.State?.SourceId is not null)return false;
        }else{
            if(report.Sharing is not true||list.Length>24||
               list.Any(row=>row is null||!MediaSource.ValidId(row.Id)||row.Label is not {Length:>0 and <=80}||
                             row.Label.Any(c=>char.IsControl(c)||char.GetUnicodeCategory(c)==System.Globalization.UnicodeCategory.Format))||
               list.Select(row=>row.Id).Distinct(StringComparer.Ordinal).Count()!=list.Length||
               !(report.SourceMode=="auto"&&report.SelectedSourceId is null||
                 report.SourceMode=="manual"&&MediaSource.ValidId(report.SelectedSourceId)))return false;
            if(report.State is { } active&&(!list.Any(row=>row.Id==active.SourceId)||
               report.SourceMode=="manual"&&report.SelectedSourceId!=active.SourceId))return false;
        }
        return report.State is not { } s||
            report.Sharing is not false&&s.Session is {Length:36}&&Guid.TryParseExact(s.Session,"D",out _)&&TextValid(s.Title)&&TextValid(s.Artist)&&
            s.Playback is "Playing" or "Paused" or "Stopped" or "Buffering"&&(s.Actions&~31)==0;
    }
    bool Fresh(DateTimeOffset now)=>received is { } timestamp&&now-timestamp<=TimeSpan.FromSeconds(4);
    public PhonePanelStatus Snapshot(){
        lock(gate){
            if(received is null)return new(PhoneAvailability.Awaiting);
            if(!Fresh(clock.GetUtcNow()))return new(PhoneAvailability.Expired);
            if(state is { } s)return new(PhoneAvailability.Active,s,sources,mode,selection);
            return new(sharing switch{
                true=>PhoneAvailability.Empty,
                false=>PhoneAvailability.Disabled,
                _=>PhoneAvailability.Awaiting
            },null,sources,mode,selection);
        }
    }
    public PhoneState? Get()=>Snapshot().Media;
    bool Pending(DateTimeOffset now)=>queued is not null&&now-issued<=TimeSpan.FromSeconds(3);
    bool CanChoose(string? id)=>sources is not null&&(id is null||sources.Any(x=>x.Id==id));
    public bool QueueSource(string? id){
        lock(gate){
            var now=clock.GetUtcNow();
            if(!Fresh(now)||!CanChoose(id)||Pending(now))return false;
            queued=new(Guid.NewGuid().ToString("D"),state?.Session??EmptySession,"source",id);issued=now;return true;
        }
    }
    public bool Queue(string session,string action){
        lock(gate){
            var now=clock.GetUtcNow();
            if(!Fresh(now)||state is not { } s||s.Session!=session||(s.Actions&Bit(action))==0||Pending(now))return false;
            queued=new(Guid.NewGuid().ToString("D"),session,action,s.SourceId);issued=now;return true;
        }
    }
    public PhoneCommand? Exchange(PhoneState? next,bool? reportedSharing=null,MediaSource[]? nextSources=null,
                                  string? nextMode=null,string? nextSelection=null){
        lock(gate){
            var now=clock.GetUtcNow();
            var command=queued;
            queued=null;state=next;sharing=reportedSharing;received=now;mode=nextMode;selection=nextSelection;
            if(nextSources is null||sources is null||!sources.SequenceEqual(nextSources))sources=nextSources;
            if(command is null||now-issued>TimeSpan.FromSeconds(3))return null;
            if(command.Action=="source")return CanChoose(command.SourceId)?command:null;
            return next is not null&&command.Session==next.Session&&command.SourceId==next.SourceId&&
                (next.Actions&Bit(command.Action))!=0?command:null;
        }
    }
    public void Clear(){lock(gate){state=null;queued=null;sharing=null;received=null;sources=null;mode=null;selection=null;}}
}
