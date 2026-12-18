using System.Security.Cryptography;

namespace Ruve.Media;

public static class ImpressWindowPolicy
{
    public const uint PreviousKey=0x21, NextKey=0x22;
    public static uint Key(string? command)=>command switch{"previous"=>PreviousKey,"next"=>NextKey,_=>0};
    public static bool Slideshow(bool trusted,bool exactRoot,bool active,bool fullscreen,bool undecorated,bool noModal,string kind,string title)
    {
        if(!(trusted&&exactRoot&&active&&fullscreen&&undecorated&&noModal)||kind!="SALTMPSUBFRAME"||
           title.Length is <13 or >1023||title.Any(char.IsControl))return false;
        // Only upstream STR_FULLSCREEN_SLIDESHOW English/Russian. Do not use document names,
        // editor captions or the STR_FULLSCREEN_CONSOLE title to identify a presentation.
        foreach(string prefix in new[]{"Presenting: ","Демонстрируется: "})
            if(title.StartsWith(prefix,StringComparison.Ordinal)&&!string.IsNullOrWhiteSpace(title[prefix.Length..]))
                return !title.EndsWith(" - LibreOffice Impress",StringComparison.OrdinalIgnoreCase)&&
                    !title.EndsWith(" — LibreOffice Impress",StringComparison.OrdinalIgnoreCase);
        return false;
    }
}

// Stable while untouched, short-lived, independently single-use within the paired PresentationAccess.
public sealed class ImpressDispatchLease<T> where T:struct
{
    readonly object gate=new();
    static readonly TimeSpan Life=TimeSpan.FromSeconds(4), MinGap=TimeSpan.FromMilliseconds(350);
    T? target;
    string? id;
    long issuedAt;
    long? lastAttempt;
    public string? Observe(T? validTarget,long milliseconds){
        lock(gate){
            if(validTarget is null){target=null;id=null;return null;}
            if(id is null||!target.Equals(validTarget)||milliseconds-issuedAt>=Life.TotalMilliseconds){
                target=validTarget;issuedAt=milliseconds;id="impress:"+Convert.ToHexString(RandomNumberGenerator.GetBytes(24));
            }
            return id;
        }
    }
    public bool Consume(string candidate,T validTarget,uint key,long milliseconds){
        lock(gate){
            if(key is not (ImpressWindowPolicy.NextKey or ImpressWindowPolicy.PreviousKey)||id is null||
                id!=candidate||!target.Equals(validTarget)||milliseconds<issuedAt||milliseconds-issuedAt>=Life.TotalMilliseconds||
                lastAttempt is long last&&milliseconds-last<MinGap.TotalMilliseconds)return false;
            id=null;target=null;lastAttempt=milliseconds;return true;
        }
    }
}

