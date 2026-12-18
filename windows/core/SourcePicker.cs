namespace Ruve.Media;

// Group only picker rows. This never aliases opaque session IDs or retargets commands.
public sealed record SourceCandidate(MediaSource Row,string? AppId,bool Current,bool Selected,bool Inert=false,
    SessionMirror? Mirror=null);
public sealed record SessionMirror(string Item,int Playback,int Capabilities,long Start,long End,long Position,long Updated);
public static class SourcePicker
{
    public static MediaSource[] Rows(IEnumerable<SourceCandidate> sessions)
    {
        var kept=new List<SourceCandidate>();
        var known=new Dictionary<string,List<SourceCandidate>>(StringComparer.Ordinal);
        foreach(var s in sessions){
            if(string.IsNullOrWhiteSpace(s.AppId)){kept.Add(s);continue;}
            if(!known.TryGetValue(s.AppId,out var group)){group=[];known.Add(s.AppId,group);}
            group.Add(s);
        }
        foreach(var group in known.Values){
            bool credible=group.Any(row=>!row.Inert);
            var mirrors=new HashSet<SessionMirror>();
            bool keptIdle=false;
            foreach(var s in group.OrderByDescending(row=>row.Selected).ThenByDescending(row=>row.Current)){
                // An explicit manual selection is always kept, even if now inert.
                if(!s.Selected&&s.Inert&&!s.Current&&(credible||keptIdle))continue;
                if(s.Inert)keptIdle=true;
                if(s.Mirror is { } fingerprint&&!mirrors.Add(fingerprint)&&!s.Selected)continue;
                kept.Add(s);
            }
        }
        var rows=kept.OrderByDescending(x=>x.Selected).ThenByDescending(x=>x.Current)
            .ThenBy(x=>x.Row.Label,StringComparer.CurrentCultureIgnoreCase).ThenBy(x=>x.Row.Id,StringComparer.Ordinal)
            .Take(24).ToArray();
        var stableLabels=new Dictionary<string,string>(StringComparer.Ordinal);
        foreach(var family in rows.GroupBy(x=>x.Row.Label,StringComparer.CurrentCultureIgnoreCase)){
            var same=family.OrderBy(x=>x.Row.Id,StringComparer.Ordinal).ToArray();
            if(same.Length==1)continue;
            for(int i=0;i<same.Length;i++){
                string label=same[i].Row.Label;
                string suffix=$" ({i+1})";
                stableLabels[same[i].Row.Id]=label[..Math.Min(label.Length,80-suffix.Length)]+suffix;
            }
        }
        return rows.Select(x=>stableLabels.TryGetValue(x.Row.Id,out string? label)?x.Row with{Label=label}:x.Row).ToArray();
    }
}
