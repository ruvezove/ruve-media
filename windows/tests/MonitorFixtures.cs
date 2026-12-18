using Ruve.Media;

static class MonitorFixtures{
    public static async Task Run(){
        static void Assert(bool pass,string msg){if(!pass)throw new Exception(msg);Console.WriteLine("PASS MONITOR "+msg);}
        var old=new MonitorInput(new(100,250,50),1000,900,90,false,new Dictionary<string,MonitorNet>{{"private-if",new(5,10)}},2000,500);
        var raw=old with{Cpu=new(120,300,70),Network=new Dictionary<string,MonitorNet>{{"private-if",new(1005,610)}}};
        var ready=MonitorAccess.Measure(raw,old,2,123L);
        Assert(ready.CpuPercent==71&&ready.RamUsedBytes==100&&ready.StorageFreeBytes==500,"CPU subtracts idle already included in kernel plus user");
        Assert(ready.NetRxBytesPerSecond==500&&ready.NetTxBytesPerSecond==300,"rate is aggregate bytes divided by monotonic time");
        var invalid=MonitorAccess.Measure(raw with{RamAvailable=3000,StorageFree=-1,Battery=255,Cpu=new(1,1,1)},old,2,123);
        Assert(invalid.RamTotalBytes is null&&invalid.RamUsedBytes is null&&invalid.StorageFreeBytes is null&&invalid.BatteryPercent is null&&invalid.CpuPercent is null,"counter reset and invalid figures become null");
        var reset=MonitorAccess.Measure(raw with{Network=new Dictionary<string,MonitorNet>{{"new-private-if",new(1005,610)}}},old,2,123);
        Assert(reset.NetRxBytesPerSecond is null&&MonitorAccess.Measure(raw,old,20,123).CpuPercent is null,"changed interfaces and stale deltas skipped");
        var clock=new FakeClock();var host=new MonitorSourceFixture();
        var m=new MonitorAccess(host,clock);
        Assert(await m.Read(default) is null&&host.Calls==0,"default off with no OS calls");
        Assert(m.Enable(true),"enable explicit");
        var first=await m.Read(default);
        Assert(first is { SampledAtUnixMs:not null,CpuPercent:null,RamTotalBytes:1000 }&&host.Calls==1,"first sample bounded, no fake baseline");
        await Task.WhenAll(Enumerable.Range(0,20).Select(_=>m.Read(default)));
        Assert(host.Calls==1,"parallel polls share sample without extra native reads");
        m.Enable(false);
        Assert(await m.Read(default) is null&&host.Calls==1,"disable drops cache immediately");
        m.Enable(true);
        Assert((await m.Read(default))?.RamTotalBytes is null&&host.Calls==1,"re-enabling can't reuse retained sample or bypass cap");
        clock.Ticks+=TimeSpan.TicksPerSecond;
        Assert((await m.Read(default))?.RamTotalBytes==1000&&host.Calls==2,"fresh observation after grant");
        m.Enable(false);m.Enable(true);clock.Ticks+=TimeSpan.TicksPerSecond;host.Block=true;
        var inFlight=m.Read(default);
        Assert(host.Entered.Wait(300),"slow synthetic source entered");
        m.Enable(false);m.Enable(true);host.Release.Set();
        Assert(await inFlight is null&&host.Calls==3,"late work from old grant cannot return");
    }
    sealed class FakeClock:TimeProvider{
        public long Ticks;
        public override long TimestampFrequency=>TimeSpan.TicksPerSecond;
        public override long GetTimestamp()=>Ticks;
    }
}

sealed class MonitorSourceFixture:IMonitorSource{
    public int Calls;
    public bool Block;
    public readonly ManualResetEventSlim Entered=new();
    public readonly ManualResetEventSlim Release=new();
    public MonitorInput Read(){
        Interlocked.Increment(ref Calls);
        if(Block){Entered.Set();Release.Wait(TimeSpan.FromSeconds(2));}
        return new(new(11,12,13),1000,400,null,true,null,5000,3000);
    }
}

