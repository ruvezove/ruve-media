namespace Ruve.Media;

public enum SourceWorkability { Unknown, Inert, Workable }

// IDs represent an observed live session, not an app/package or an address.
public sealed class SessionSourceRegistry<TKey> where TKey:notnull
{
    Dictionary<TKey,MediaSource> current=new();
    public string? ManualId {get;private set;}
    public string? ManualAppId {get;private set;}
    public bool ManualRebound {get;private set;}
    public MediaSource[] Observe(IEnumerable<(TKey Key,string Label)> sessions)
    {
        var updated=new Dictionary<TKey,MediaSource>();
        foreach(var (key,label) in sessions)
            updated.TryAdd(key,new(current.TryGetValue(key,out var prior)?prior.Id:Guid.NewGuid().ToString("N"),label));
        current=updated;
        return current.Values.ToArray();
    }
    public bool Pick(string? id,string? appId=null)
    {
        if(id is not null&&!current.Values.Any(row=>row.Id==id))return false;
        ManualId=id;
        ManualAppId=id is not null&&!string.IsNullOrWhiteSpace(appId)?appId:null;
        ManualRebound=false;
        return true;
    }
    public bool Rebind(IEnumerable<(TKey Key,string? AppId,SourceWorkability Workability)> snapshot,bool complete)
    {
        if(!complete||ManualId is null||ManualAppId is null||current.Values.Any(row=>row.Id==ManualId))return false;
        MediaSource? replacement=null;
        foreach(var (key,app,workability) in snapshot){
            if(!string.Equals(app,ManualAppId,StringComparison.Ordinal)||workability==SourceWorkability.Inert)continue;
            // Unknown exact-app candidates prevent guessing, as do two workable raw sessions,
            // including sessions that happen to have a single deduplicated picker row.
            if(workability!=SourceWorkability.Workable||replacement is not null||!current.TryGetValue(key,out replacement))return false;
        }
        if(replacement is null)return false;
        ManualId=replacement.Id;
        ManualRebound=true;
        return true;
    }
    public MediaSource? Find(TKey key)=>current.GetValueOrDefault(key);
    public MediaSource? Active(TKey automatic)=>ManualId is null?Find(automatic):current.Values.FirstOrDefault(row=>row.Id==ManualId);
    public void Clear(){current.Clear();ManualId=null;ManualAppId=null;ManualRebound=false;}
}
