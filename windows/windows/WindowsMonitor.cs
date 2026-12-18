using System.Net.NetworkInformation;
using System.Runtime.InteropServices;
using System.Text;

namespace Ruve.Media;

sealed class WindowsMonitor:IMonitorSource
{
    public MonitorInput Read(){
        MonitorCpu? cpu=GetActiveProcessorGroupCount()==1&&GetSystemTimes(out var idle,out var kernel,out var user)?new(idle,kernel,user):null;
        long? total=null,available=null;
        var memory=new Memory{Length=(uint)Marshal.SizeOf<Memory>()};
        if(GlobalMemoryStatusEx(ref memory)&&memory.TotalPhys<=long.MaxValue&&memory.AvailablePhys<=memory.TotalPhys){
            total=(long)memory.TotalPhys;available=(long)memory.AvailablePhys;
        }
        int? battery=null;
        bool? ac=null;
        if(GetSystemPowerStatus(out var power)){
            if(power.AcLineStatus<=1)ac=power.AcLineStatus==1;
            if(power.BatteryLifePercent<=100&&(power.BatteryFlag==255||(power.BatteryFlag&128)==0))battery=power.BatteryLifePercent;
        }
        var network=Network();
        var (disk,free)=Storage();
        return new(cpu,total,available,battery,ac,network,disk,free);
    }
    static IReadOnlyDictionary<string,MonitorNet>? Network(){
        try{
            Dictionary<string,MonitorNet> values=new(StringComparer.OrdinalIgnoreCase);
            foreach(var adapter in NetworkInterface.GetAllNetworkInterfaces()){
                if(adapter.OperationalStatus!=OperationalStatus.Up||adapter.NetworkInterfaceType is not (NetworkInterfaceType.Ethernet or
                    NetworkInterfaceType.GigabitEthernet or NetworkInterfaceType.FastEthernetFx or NetworkInterfaceType.FastEthernetT or NetworkInterfaceType.Wireless80211))continue;
                var stats=adapter.GetIPStatistics();
                if(stats.BytesReceived<0||stats.BytesSent<0||!values.TryAdd(adapter.Id,new(stats.BytesReceived,stats.BytesSent)))return null;
            }
            return values;
        }catch(NetworkInformationException){return null;}
    }
    static (long?,long?) Storage(){
        try{
            long total=0,free=0;
            HashSet<string> observed=new(StringComparer.OrdinalIgnoreCase);
            foreach(var volume in DriveInfo.GetDrives()){
                if(volume.DriveType!=DriveType.Fixed||!volume.IsReady)continue;
                var key=new StringBuilder(64);
                // Ignore substitutes, unmapped paths and duplicate drive letters for one Windows volume.
                if(!GetVolumeNameForVolumeMountPoint(volume.Name,key,(uint)key.Capacity))continue;
                if(!observed.Add(key.ToString()))continue;
                total=checked(total+volume.TotalSize);
                free=checked(free+volume.TotalFreeSpace);
            }
            return total>0&&free>=0&&free<=total?(total,free):(null,null);
        }catch(Exception x)when(x is IOException or UnauthorizedAccessException or OverflowException){return (null,null);}
    }
    [StructLayout(LayoutKind.Sequential)] struct Memory{
        public uint Length,Load;
        public ulong TotalPhys,AvailablePhys,TotalPageFile,AvailablePageFile,TotalVirtual,AvailableVirtual,AvailableExtendedVirtual;
    }
    [StructLayout(LayoutKind.Sequential)] struct Power{
        public byte AcLineStatus,BatteryFlag,BatteryLifePercent,SystemStatusFlag;
        public uint BatteryLifeTime,BatteryFullLifeTime;
    }
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool GetSystemTimes(out ulong idle,out ulong kernel,out ulong user);
    [DllImport("kernel32.dll")] static extern ushort GetActiveProcessorGroupCount();
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)] static extern bool GlobalMemoryStatusEx(ref Memory stats);
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)] static extern bool GetSystemPowerStatus(out Power status);
    [DllImport("kernel32.dll",EntryPoint="GetVolumeNameForVolumeMountPointW",CharSet=CharSet.Unicode)]
    [return:MarshalAs(UnmanagedType.Bool)] static extern bool GetVolumeNameForVolumeMountPoint(string path,StringBuilder output,uint size);
}

