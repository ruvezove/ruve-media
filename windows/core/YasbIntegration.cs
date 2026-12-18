using System.Security.Cryptography;
using System.Text.Json;

namespace Ruve.Media;

public interface IYasbLocal
{
    bool Arm();
    string? Read(string field);
    bool WriteRequest(string request);
    void ClearIf(string request);
}
public sealed record YasbStatus(bool Supported,bool Available,bool PowerCarouselEnabled=false,string? Revision=null);
public sealed class YasbIntegration(IYasbLocal? local)
{
    readonly object gate=new();
    bool enabled,waiting;
    int epoch;
    string? pending;
    Lease? lease;
    sealed record State(string Instance,int Generation,bool Effective);
    sealed record Lease(State State,string Revision,long At);
    public bool Supported=>local is not null;
    public bool ReadyForBulk {get{lock(gate)return enabled||local is not null&&Fresh(local) is not null;}}
    public bool EnableForBulk(){
        lock(gate){
            if(enabled)return true;
            if(local is null||Fresh(local) is null)return false;
            enabled=true;epoch++;lease=null;
            return true;
        }
    }
    public bool Enabled{get{lock(gate)return enabled;}}
    public bool Enable(bool value)
    {
        lock(gate){
            if(value==enabled)return true;
            if(value&&(local is null||!local.Arm()))return false;
            enabled=value;epoch++;lease=null;
            if(pending is { } p){local?.ClearIf(p);pending=null;}
            return true;
        }
    }
    public YasbStatus Read(){
        lock(gate){
            if(local is null)return new(false,false);
            if(!enabled||waiting||Fresh(local) is not { } s){lease=null;return new(true,false);}
            var now=Environment.TickCount64;
            if(lease is null||lease.State!=s||now-lease.At>4500)
                lease=new(s,Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant(),now);
            return new(true,true,s.Effective,lease.Revision);
        }
    }
    public async Task<(int Code,YasbStatus? Result)> Set(bool requested,string revision,Func<bool> authorized,CancellationToken ct)
    {
        if(!Id(revision)||!authorized())return (409,null);
        IYasbLocal dest; State before; int marker,number;string id,request;
        lock(gate){
            if(!enabled||local is null)return (503,null);
            dest=local;
            if(waiting||lease is null||Environment.TickCount64-lease.At>4500||lease.Revision!=revision)return (409,null);
            before=lease.State;lease=null;
            if(Fresh(local)!=before)return (409,null);
            int upto=before.Generation;
            if(Parse(local.Read("powerCarouselRequest"),"v","id","instance","generation","powerCarouselEnabled") is { } existing
                &&Version(existing)&&existing["instance"].ValueKind==JsonValueKind.String&&existing["instance"].GetString()==before.Instance
                &&existing["generation"].ValueKind==JsonValueKind.Number&&existing["generation"].TryGetInt32(out var prior)&&prior>upto)upto=prior;
            if(upto==int.MaxValue)return (409,null);
            number=upto+1;
            id=Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
            request=JsonSerializer.Serialize(new {v=1,id,instance=before.Instance,generation=number,powerCarouselEnabled=requested});
            waiting=true;pending=request;marker=epoch;
        }
        try{
            if(ct.IsCancellationRequested||!authorized())return (409,null);
            lock(gate){
                if(!enabled||epoch!=marker||pending!=request||Fresh(dest)!=before)return (409,null);
                if(!dest.WriteRequest(request))return (503,null);
            }
            var deadline=Environment.TickCount64+1600;
            while(Environment.TickCount64<deadline){
                if(ct.IsCancellationRequested||!authorized())return (409,null);
                lock(gate){
                    if(!enabled||epoch!=marker||pending!=request)return (409,null);
                    var found=Fresh(dest);
                    if(found is not null&&found.Instance!=before.Instance)return (409,null);
                    var ack=Parse(dest.Read("powerCarouselAck"),"v","id","powerCarouselEnabled");
                    if(ack is not null&&Version(ack)&&ack["id"].ValueKind==JsonValueKind.String&&ack["id"].GetString()==id&&
                        Bool(ack["powerCarouselEnabled"],out bool effective)&&found is not null&&
                        found.Generation==number&&found.Effective==effective){
                        if(requested!=effective)return (409,null);
                        lease=new(found,Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant(),Environment.TickCount64);
                        return (200,new(true,true,effective,lease.Revision));
                    }
                }
                await Task.Delay(65,ct);
            }
            return (503,null);
        }catch(OperationCanceledException){return (409,null);}
        finally{
            lock(gate){
                if(pending==request){dest.ClearIf(request);pending=null;}
                waiting=false;
            }
        }
    }
    public static bool Id(string? s)=>s is { Length:32 }&&s.All(c=>c is >= 'a' and <= 'f' or >= '0' and <= '9');
    static bool Bool(JsonElement j,out bool b){b=j.ValueKind==JsonValueKind.True;return j.ValueKind is JsonValueKind.True or JsonValueKind.False;}
    static bool Version(Dictionary<string,JsonElement> o)=>o["v"].ValueKind==JsonValueKind.Number&&o["v"].TryGetInt32(out var v)&&v==1;
    static State? Fresh(IYasbLocal local){
        var o=Parse(local.Read("powerCarouselState"),"v","instance","effective","heartbeatUnixMs","generation");
        if(o is null||!Version(o)||o["instance"].ValueKind!=JsonValueKind.String||!Id(o["instance"].GetString())||
            !Bool(o["effective"],out var effective)||o["heartbeatUnixMs"].ValueKind!=JsonValueKind.Number||
            !o["heartbeatUnixMs"].TryGetInt64(out long heartbeat)||o["generation"].ValueKind!=JsonValueKind.Number||
            !o["generation"].TryGetInt32(out int generation)||generation<0)return null;
        var now=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        return heartbeat<now-7000||heartbeat>now+1200?null:new(o["instance"].GetString()!,generation,effective);
    }
    static Dictionary<string,JsonElement>? Parse(string? raw,params string[] fields){
        if(raw is null||raw.Length>512)return null;
        try{
            using var d=JsonDocument.Parse(raw,new JsonDocumentOptions{MaxDepth=3});
            if(d.RootElement.ValueKind!=JsonValueKind.Object)return null;
            var map=new Dictionary<string,JsonElement>(StringComparer.Ordinal);
            foreach(var p in d.RootElement.EnumerateObject())
                if(!fields.Contains(p.Name,StringComparer.Ordinal)||!map.TryAdd(p.Name,p.Value.Clone()))return null;
            return map.Count==fields.Length?map:null;
        }catch(JsonException){return null;}
    }
}
