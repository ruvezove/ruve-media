namespace Ruve.Media;

public sealed record MonitorSnapshot(bool Enabled=true,long? SampledAtUnixMs=null,int? CpuPercent=null,
    long? RamTotalBytes=null,long? RamUsedBytes=null,int? BatteryPercent=null,bool? OnAcPower=null,
    long? NetRxBytesPerSecond=null,long? NetTxBytesPerSecond=null,long? StorageTotalBytes=null,long? StorageFreeBytes=null);
public sealed record MonitorCpu(ulong Idle,ulong Kernel,ulong User);
public sealed record MonitorNet(long Rx,long Tx);
public sealed record MonitorInput(MonitorCpu? Cpu=null,long? RamTotal=null,long? RamAvailable=null,int? Battery=null,bool? Ac=null,
    IReadOnlyDictionary<string,MonitorNet>? Network=null,long? StorageTotal=null,long? StorageFree=null);
public interface IMonitorSource {MonitorInput Read();}
public sealed class MonitorAccess(IMonitorSource? source,TimeProvider clock)
{
    readonly object gate=new();
    readonly MonitorSnapshot empty=new();
    MonitorInput? previous;
    long previousStart;
    MonitorSnapshot? cached;
    long? lastStarted;
    long generation;
    bool enabled;
    Task? work;
    public bool Supported=>source is not null;
    public long Generation{get{lock(gate)return generation;}}
    public bool Enabled{get{lock(gate)return enabled;}}
    public bool Enable(bool next){
        lock(gate){
            if(next&&!Supported)return false;
            if(enabled==next)return true;
            enabled=next;generation++;previous=null;cached=null;
            return true;
        }
    }
    public async Task<MonitorSnapshot?> Read(CancellationToken cancellationToken){
        Task? ready;
        long version;
        lock(gate){
            if(!enabled)return null;
            long now=clock.GetTimestamp();
            if(work is null&&(lastStarted is null||clock.GetElapsedTime(lastStarted.Value,now)>=TimeSpan.FromSeconds(1))){
                long epoch=generation;lastStarted=now;
                work=Task.Run(()=>Sample(epoch,now));
            }
            if(cached is not null&&clock.GetElapsedTime(previousStart,now)<=TimeSpan.FromSeconds(4))return cached;
            ready=work;version=generation;
        }
        if(ready is not null)
            try{await ready.WaitAsync(TimeSpan.FromMilliseconds(350),cancellationToken);}
            catch(TimeoutException){}
        lock(gate){
            if(!enabled||version!=generation)return null;
            return cached is not null&&clock.GetElapsedTime(previousStart)<=TimeSpan.FromSeconds(4)?cached:empty;
        }
    }
    void Sample(long epoch,long stamp){
        MonitorInput? input=null;
        try{input=source!.Read();}
        catch(Exception x)when(x is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception or InvalidOperationException or OverflowException or ArgumentException){}
        finally{
            lock(gate){
                if(input is not null&&enabled&&epoch==generation&&clock.GetElapsedTime(stamp)<=TimeSpan.FromSeconds(4)){
                    var seconds=previous is null?0:clock.GetElapsedTime(previousStart,stamp).TotalSeconds;
                    cached=Measure(input,previous,seconds,clock.GetUtcNow().ToUnixTimeMilliseconds());previous=input;previousStart=stamp;
                }
                work=null;
            }
        }
    }
    public static MonitorSnapshot Measure(MonitorInput now,MonitorInput? before,double seconds,long unix){
        int? cpu=null;
        if(seconds is >=1 and <=10&&now.Cpu is { } c&&before?.Cpu is { } b&&c.Idle>=b.Idle&&c.Kernel>=b.Kernel&&c.User>=b.User){
            double idle=c.Idle-b.Idle,total=(double)(c.Kernel-b.Kernel)+(c.User-b.User);
            if(total>0&&idle<=total)cpu=(int)Math.Round((1-idle/total)*100,MidpointRounding.AwayFromZero);
        }
        var ram=Pair(now.RamTotal,now.RamAvailable);
        var disk=Pair(now.StorageTotal,now.StorageFree);
        var (rx,tx)=NetworkRate(now.Network,before?.Network,seconds);
        return new(true,unix,cpu,ram.Total,ram.Total-ram.Free,now.Battery is >=0 and <=100?now.Battery:null,now.Ac,rx,tx,disk.Total,disk.Free);
    }
    static (long? Total,long? Free) Pair(long? total,long? free)=>total>0&&free>=0&&free<=total?(total,free):(null,null);
    static (long?,long?) NetworkRate(IReadOnlyDictionary<string,MonitorNet>? now,IReadOnlyDictionary<string,MonitorNet>? old,double seconds){
        if(seconds is <1 or >10||now is not {Count:>0}||old is null||now.Count!=old.Count)return (null,null);
        double rx=0,tx=0;
        foreach(var (id,current) in now){
            if(!old.TryGetValue(id,out var previous)||previous.Rx<0||previous.Tx<0||current.Rx<previous.Rx||current.Tx<previous.Tx)return (null,null);
            rx+=current.Rx-previous.Rx;tx+=current.Tx-previous.Tx;
        }
        return rx/seconds>=long.MaxValue||tx/seconds>=long.MaxValue?(null,null):((long)(rx/seconds),(long)(tx/seconds));
    }
}

