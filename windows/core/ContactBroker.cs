using System.Globalization;
using System.Net;
using System.Text;

namespace Ruve.Media;

public sealed record ContactRow(string Name,string? Mask);
public sealed record ContactQuery(string RequestId,string Query,long TtlMs);
public sealed record ContactResult(string Status,ContactRow[]? Contacts=null);
public sealed record ContactState(bool Enabled,bool Pending,bool Ready,int Seconds=0,long ViewRevision=0,bool SnapshotMode=false,int? SnapshotCount=null,string? PendingId=null);
public sealed record ContactOpen(string Status,string? LeaseId=null,long? TtlMs=null,bool SnapshotMode=false);
public sealed class ContactBroker(TimeProvider clock)
{
    sealed record Grant(long Pair,IPAddress Peer,string Nonce,long Stamp,string? LeaseId,bool SnapshotMode);
    sealed record Work(string Id,string Query,long Stamp,TaskCompletionSource<ContactResult> Reply);
    static readonly TimeSpan PendingLife=TimeSpan.FromSeconds(30),LeaseLife=TimeSpan.FromSeconds(60),QueryLife=TimeSpan.FromSeconds(8);
    readonly object gate=new();
    readonly Queue<long> queries=new();
    readonly HashSet<string> retired=new(StringComparer.Ordinal);
    public const int SnapshotChunkMax=100,SnapshotMax=5000;
    static readonly TimeSpan HeartbeatLife=TimeSpan.FromSeconds(6),PreparationLife=TimeSpan.FromSeconds(20);
    Grant? grant;
    ITimer? expiration;
    long? heartbeat;
    List<ContactRow>? staging;
    ContactRow[]? snapshot;
    Work? work;
    bool enabled,delivered;
    long? lastAsk;
    long generation,viewRevision;
    public long Generation{get{lock(gate)return generation;}}
    public bool Enabled{get{lock(gate)return enabled;}}
    internal static readonly ContactResult Unavailable=new("unavailable");
    public void Enable(bool on){
        lock(gate){
            if(on==enabled)return;
            enabled=on;generation++;Drop();retired.Clear();
        }
    }
    void Drop(){
        if(grant is { } prior){retired.Add(prior.Nonce);viewRevision++;}
        grant=null;
        heartbeat=null;staging=null;snapshot=null;
        expiration?.Dispose();expiration=null;
        ClearWork(Unavailable);
    }
    void ClearWork(ContactResult result){
        var prior=work;work=null;delivered=false;
        prior?.Reply.TrySetResult(result);
    }
    void Prune(long now){
        if(grant is { } g&&clock.GetElapsedTime(g.Stamp,now)>=(g.LeaseId is null?PendingLife:LeaseLife))Drop();
        else if(grant is {SnapshotMode:true,LeaseId:not null} approved&&(heartbeat is long pulse
            ?clock.GetElapsedTime(pulse,now)>=HeartbeatLife:clock.GetElapsedTime(approved.Stamp,now)>=PreparationLife))Drop();
        if(work is { } w&&clock.GetElapsedTime(w.Stamp,now)>=QueryLife)ClearWork(Unavailable);
    }
    static bool Bound(Grant g,long pair,IPAddress peer)=>g.Pair==pair&&g.Peer.Equals(peer);
    long Left(long from,long now,TimeSpan length)=>Math.Max(0,(long)Math.Ceiling((length-clock.GetElapsedTime(from,now)).TotalMilliseconds));
    public ContactState State(){
        lock(gate){
            long now=clock.GetTimestamp();Prune(now);
            if(!enabled||grant is not { } g)return new(enabled,false,false,0,viewRevision);
            var left=Left(g.Stamp,now,g.LeaseId is null?PendingLife:LeaseLife);
            return new(true,g.LeaseId is null,g.LeaseId is not null,(int)Math.Ceiling(left/1000d),viewRevision,g.SnapshotMode,snapshot?.Length,g.LeaseId is null?g.Nonce:null);
        }
    }
    public string? PendingNonce(){
        lock(gate){Prune(clock.GetTimestamp());return grant is {LeaseId:null} p?p.Nonce:null;}
    }
    public bool Approve(string pending,bool allow,bool snapshotMode=false){
        lock(gate){
            long now=clock.GetTimestamp();Prune(now);
            if(!enabled||grant is not {LeaseId:null} p||p.Nonce!=pending||allow&&p.SnapshotMode!=snapshotMode)return false;
            if(allow){
                grant=p with{Stamp=now,LeaseId=Guid.NewGuid().ToString("N")};viewRevision++;
                if(p.SnapshotMode){

                    expiration=clock.CreateTimer(_=>{lock(gate)Prune(clock.GetTimestamp());},null,TimeSpan.FromSeconds(1),TimeSpan.FromSeconds(1));
                }
            }
            else Drop();
            return true;
        }
    }
    public void Revoke(){lock(gate){generation++;Drop();}}
    public ContactOpen Open(long pair,IPAddress peer,string nonce,bool snapshotMode=false){
        lock(gate){
            long now=clock.GetTimestamp();Prune(now);
            if(!enabled)return new("disabled");
            if(grant is { } g){
                if(!Bound(g,pair,peer)||g.Nonce!=nonce||g.SnapshotMode!=snapshotMode)return new("busy");
                return g.LeaseId is null?new("pending"):new("ready",g.LeaseId,Left(g.Stamp,now,LeaseLife),g.SnapshotMode);
            }
            if(retired.Contains(nonce))return new("denied");
            if(retired.Count>=256)return new("busy");
            grant=new(pair,peer,nonce,now,null,snapshotMode);
            return new("pending");
        }
    }
    public (bool Accepted,ContactQuery? Query) Poll(long pair,IPAddress peer,string lease){
        lock(gate){
            long now=clock.GetTimestamp();Prune(now);
            if(!enabled||grant is not { } g||g.LeaseId!=lease||!Bound(g,pair,peer))return (false,null);
            if(g.SnapshotMode){if(heartbeat.HasValue)heartbeat=now;return (true,null);}
            if(work is not { } w||delivered)return (true,null);
            delivered=true;
            return (true,new(w.Id,w.Query,Left(w.Stamp,now,QueryLife)));
        }
    }
    public bool Answer(long pair,IPAddress peer,string lease,string request,ContactRow[] rows){
        lock(gate){
            Prune(clock.GetTimestamp());
            if(!enabled||grant is not { } g||g.LeaseId!=lease||!Bound(g,pair,peer)||work is not { } w||w.Id!=request||!delivered)return false;
            if(rows.Length>10||rows.Any(row=>!ValidRow(row,w.Query)))return false;
            ClearWork(new("ok",rows.ToArray()));return true;
        }
    }
    public bool Sync(long pair,IPAddress peer,string lease,int offset,bool last,ContactRow[] rows){
        lock(gate){
            long now=clock.GetTimestamp();Prune(now);
            if(!enabled||grant is not {SnapshotMode:true} g||g.LeaseId!=lease||!Bound(g,pair,peer)||snapshot is not null)
                return false;
            int count=staging?.Count??0;
            if(offset!=count)return false; // Never replay a chunk after a lost response.
            if(rows.Length>SnapshotChunkMax||rows.Length>SnapshotMax-count||(!last&&(rows.Length==0||rows.Length==SnapshotMax-count))
                ||rows.Any(row=>!ValidProjection(row))){
                Drop();generation++;return false;
            }
            heartbeat=now;
            staging??=new();
            staging.AddRange(rows);
            if(last){snapshot=staging.ToArray();staging=null;viewRevision++;}
            return true;
        }
    }
    public void Close(long pair,IPAddress peer,string? lease,string? nonce){
        lock(gate){
            Prune(clock.GetTimestamp());
            if(grant is not { } g||!Bound(g,pair,peer))return;
            if(lease is not null&&lease==g.LeaseId||lease is null&&g.LeaseId is null&&nonce==g.Nonce){generation++;Drop();}
        }
    }
    public async Task<ContactResult> Submit(string? query,CancellationToken cancel=default){
        if(!ValidQuery(query))return new("invalid");
        Work waiting;Grant selected;
        lock(gate){
            long now=clock.GetTimestamp();Prune(now);
            if(!enabled)return new("disabled");
            if(grant is not {LeaseId:not null} ready)return Unavailable;
            if(ready.SnapshotMode)
                return cancel.IsCancellationRequested||snapshot is null?Unavailable:
                    new("ok",snapshot.Where(row=>ValidRow(row,query!)).Distinct().Take(10).ToArray());
            selected=ready;
            while(queries.TryPeek(out long first)&&clock.GetElapsedTime(first,now)>=TimeSpan.FromMinutes(1))queries.Dequeue();
            if(work is not null||queries.Count>=5||lastAsk is { } stamp&&clock.GetElapsedTime(stamp,now)<TimeSpan.FromSeconds(1))return new("busy");
            queries.Enqueue(now);lastAsk=now;
            if(ready.SnapshotMode)return new("ok",snapshot!.Where(row=>ValidRow(row,query!)).Distinct().Take(10).ToArray());
            waiting=new(Guid.NewGuid().ToString("N"),query!,now,new(TaskCreationOptions.RunContinuationsAsynchronously));work=waiting;delivered=false;
        }
        try{
            var result=await waiting.Reply.Task.WaitAsync(QueryLife,cancel);
            lock(gate){Prune(clock.GetTimestamp());return !cancel.IsCancellationRequested&&ReferenceEquals(grant,selected)?result:Unavailable;}
        }
        catch(Exception x)when(x is TimeoutException or OperationCanceledException){return Unavailable;}
        finally{lock(gate)if(ReferenceEquals(work,waiting))ClearWork(Unavailable);}
    }
    public static bool ValidQuery(string? value)=>Name(value,64,3);
    public static bool ValidContactName(string? value)=>Name(value,96,1);
    static bool Name(string? value,int max,int minLetters){
        if(value is null||value.Length<minLetters||value.Length>max||value[0]==' '||value[^1]==' '||value.Contains("  ",StringComparison.Ordinal))return false;
        int letters=0;
        foreach(var point in value.EnumerateRunes()){
            if(Rune.IsLetter(point)){letters++;continue;}
            if(point.Value is ' ' or '-' or '.' or '\'' or 0x2019)continue;
            if(Rune.GetUnicodeCategory(point) is not (UnicodeCategory.NonSpacingMark or UnicodeCategory.SpacingCombiningMark or UnicodeCategory.EnclosingMark))return false;
        }
        return letters>=minLetters;
    }
    public static bool ValidProjection(ContactRow row)=>
        ValidContactName(row.Name)&&(row.Mask is null||(row.Mask.Length==4&&row.Mask.StartsWith("••",StringComparison.Ordinal)&&char.IsAsciiDigit(row.Mask[2])&&char.IsAsciiDigit(row.Mask[3])));
    static bool ValidRow(ContactRow row,string query){
        if(!ValidProjection(row))return false;
        var words=Words(row.Name);
        return Words(query).All(prefix=>words.Any(word=>word.StartsWith(prefix,StringComparison.OrdinalIgnoreCase)));
    }
    static string[] Words(string value)=>value.Normalize(NormalizationForm.FormC).Split([' ','-','.','\'','\u2019'],StringSplitOptions.RemoveEmptyEntries);
}

