using System.Security.Cryptography;

namespace Ruve.Media;

public sealed record PresentationSnapshot(string Status,string? Provider=null,string? Token=null,bool CanPrevious=false,bool CanNext=false,
    int? Position=null,int? Count=null);
public sealed record PresentationProbe(string Status,string? Provider=null,string? Identity=null,bool CanPrevious=false,bool CanNext=false,
    int? Position=null,int? Count=null);
public interface IPresentationProvider
{
    bool Supported {get;}
    PresentationProbe Probe();
    bool TryMove(string identity,string action,Func<bool> stillAuthorized);
}

public sealed class PresentationAccess(IPresentationProvider? provider,TimeProvider? clock=null)
{
    readonly TimeProvider time=clock??TimeProvider.System;
    readonly object gate=new();
    readonly SemaphoreSlim flight=new(1,1);
    bool enabled;
    long generation;
    string? identity,token;
    DateTimeOffset touched;
    public bool Supported=>provider?.Supported==true;
    public bool Enabled {get {lock(gate)return enabled;}}
    public bool Enable(bool active){
        lock(gate){
            if(active&&!Supported)return false;
            generation++;enabled=active;ForgetToken();return true;
        }
    }
    void ForgetToken(){token=null;identity=null;}
    bool Authorized(long revision,CancellationToken stopped){
        lock(gate)return !stopped.IsCancellationRequested&&enabled&&generation==revision;
    }
    static PresentationSnapshot MapInactive(PresentationProbe observed)
        =>new(observed.Status=="unsupported"?"unsupported":"unavailable",observed.Provider);
    public static bool Valid(string? action,string? supplied)
        =>action is "previous" or "next"&&supplied is {Length:64}&&supplied.All(c=>c is >= '0' and <= '9' or >= 'a' and <= 'f');
    public Task<PresentationSnapshot> Read(CancellationToken aborted){
        long revision;
        lock(gate){if(!enabled)return Task.FromResult(new PresentationSnapshot("disabled"));revision=generation;}
        return Task.Run(()=>{
        if(!flight.Wait(0))return new PresentationSnapshot("unavailable");
        try{
            if(!Authorized(revision,aborted))return new PresentationSnapshot("disabled");
            var observed=provider!.Probe();
            lock(gate){
                if(!enabled||generation!=revision||aborted.IsCancellationRequested)return new PresentationSnapshot("disabled");
                if(observed.Status!="ready"||observed.Identity is null){ForgetToken();return MapInactive(observed);}
                var now=time.GetUtcNow();
                if(identity!=observed.Identity||token is null||now-touched>TimeSpan.FromSeconds(10)){
                    identity=observed.Identity;token=Convert.ToHexString(RandomNumberGenerator.GetBytes(32)).ToLowerInvariant();
                }
                touched=now;
                return new PresentationSnapshot("ready",observed.Provider,token,observed.CanPrevious,observed.CanNext,observed.Position,observed.Count);
            }
        }finally{flight.Release();}
        });
    }
    public Task<bool> Move(string action,string supplied,CancellationToken aborted)=>Task.Run(()=>{
        if(!Valid(action,supplied)||!flight.Wait(0))return false;
        try{
            string expected;long revision;
            lock(gate){
                if(!enabled||aborted.IsCancellationRequested||identity is null||token!=supplied||
                   time.GetUtcNow()-touched>TimeSpan.FromSeconds(10))return false;
                expected=identity;revision=generation;
            }
            if(!Authorized(revision,aborted))return false;
            return provider!.TryMove(expected,action,()=>Authorized(revision,aborted));
        }finally{flight.Release();}
    });
}
