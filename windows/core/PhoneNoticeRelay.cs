using System.Net;
using System.Text.RegularExpressions;

namespace Ruve.Media;

public readonly record struct PhoneNoticeSnapshot(bool Enabled,bool Watching,bool Fresh,string? App=null,DateTimeOffset? Received=null);
sealed class PhoneNoticeRelay
{
    static readonly Regex Alias=new(@"^[\p{L}\p{M}0-9 ._+()&-]{1,64}$",RegexOptions.CultureInvariant);
    readonly TimeProvider clock;
    IPAddress? address;
    string? run, app;
    long seen,timestamp, displayed;
    DateTimeOffset? received;
    public bool Enabled {get;private set;}
    public bool Watching {get;private set;}
    public long Revision {get;private set;}
    public PhoneNoticeRelay(TimeProvider? time=null){clock=time??TimeProvider.System;}
    public void Enable(bool value){if(Enabled==value)return;Enabled=value;Revision++;Reset();}
    public void Watch(bool value){if(Watching==value)return;Watching=value;Revision++;Reset();}
    void Reset(){address=null;run=null;app=null;received=null;seen=displayed=timestamp=0;}
    bool Fresh()=>run is not null&&clock.GetElapsedTime(seen)<TimeSpan.FromSeconds(4);
    public PhoneNoticeSnapshot Snapshot(){
        bool fresh=Enabled&&Watching&&Fresh();
        if(!fresh){Reset();return new(Enabled,Watching,false);}
        bool visible=received is not null&&clock.GetElapsedTime(displayed)<TimeSpan.FromSeconds(10);
        return new(Enabled,Watching,true,visible?app:null,visible?received:null);
    }
    public bool? Report(IPAddress peer,string attempt,string? value){
        if(!MediaSource.ValidId(attempt)||(value is not null&&(!Alias.IsMatch(value)||string.IsNullOrWhiteSpace(value))))return null;
        if(!Enabled||!Watching)return false;
        if(!Fresh())Reset();
        if(address is not null&&(!address.Equals(peer)||run!=attempt))return false;
        if(run!=attempt){
            if(value is not null)return false; // A fresh visit always begins with an empty heartbeat.
            app=null;received=null;
        }
        address=peer;run=attempt;seen=clock.GetTimestamp();
        if(value is not null&&(received is null||clock.GetElapsedTime(timestamp)>=TimeSpan.FromSeconds(1))){
            timestamp=displayed=seen;received=clock.GetUtcNow();app=value;
        }
        return true;
    }
}
