using System.IO.Pipes;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace Ruve.Media;

sealed class ContactsPipeHost:IDisposable
{
    const uint Duplex=3,FirstInstance=0x00080000,Overlapped=0x40000000,RejectRemoteClients=8;
    static readonly string? Digest=typeof(ContactsPipeHost).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>()
        .FirstOrDefault(x=>x.Key=="RuveContactsClientSha256")?.Value;
    readonly CancellationTokenSource stop=new();
    readonly Task loop;
    readonly TaskCompletionSource<bool> ready=new(TaskCreationOptions.RunContinuationsAsynchronously);

    public static bool Provisioned=>Digest is {Length:64}&&Digest.All(char.IsAsciiHexDigit)&&File.Exists(Path.Combine(AppContext.BaseDirectory,"RuveYasbContacts.exe"));
    public static ContactsPipeHost? Start(ContactBroker scope)=>Provisioned?
        new(scope,Path.Combine(AppContext.BaseDirectory,"RuveYasbContacts.exe"),Digest!,null):null;
#if RUVE_CONTACTS_HARNESS
    internal static ContactsPipeHost StartFixture(ContactBroker scope,string path,string digest,string leaf){
        const string prefix="RuveMedia.YASBContacts.Test.";
        if(!leaf.StartsWith(prefix,StringComparison.Ordinal)||!MediaSource.ValidId(leaf[prefix.Length..])||digest.Length!=64||!digest.All(char.IsAsciiHexDigit)||
           !Path.GetFullPath(path).StartsWith(Path.GetFullPath(Path.GetTempPath()),StringComparison.OrdinalIgnoreCase))throw new ArgumentException();
        return new(scope,path,digest,leaf);
    }
    internal Task<bool> Ready=>ready.Task;
#endif
    ContactsPipeHost(ContactBroker scope,string executable,string digest,string? fixtureLeaf){
        loop=Task.Run(()=>Listen(scope,executable,digest,fixtureLeaf,ready,stop.Token));
    }
    public void Dispose(){
        stop.Cancel();
        _=loop.ContinueWith(_=>stop.Dispose(),CancellationToken.None,TaskContinuationOptions.ExecuteSynchronously,TaskScheduler.Default);
    }
    static async Task Listen(ContactBroker scope,string executable,string digest,string? fixtureLeaf,TaskCompletionSource<bool> initialized,CancellationToken cancellation){
        try{
            using var own=WindowsIdentity.GetCurrent();
            string? sid=own.User?.Value;
            if(sid is null||!ProcessIdToSessionId((uint)Environment.ProcessId,out uint session)||session==0)return;
            string path=Path.GetFullPath(executable);
            using var anchored=new TransferPath(path);
            using var immutable=anchored.ReadExact();
            byte[] actual=await SHA256.HashDataAsync(immutable,cancellation);
            if(!CryptographicOperations.FixedTimeEquals(actual,Convert.FromHexString(digest)))return;
            long registered=DateTime.UtcNow.ToFileTimeUtc();
            string key=Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(sid)))[..32];
            using var pipe=Create(fixtureLeaf??"RuveMedia.YASBContacts.v1."+key,sid);
            if(pipe is null)return;
            initialized.TrySetResult(true);
            Dictionary<string,long> replay=new(StringComparer.Ordinal);
            while(!cancellation.IsCancellationRequested){
                await pipe.WaitForConnectionAsync(cancellation);
                try{
                    using var read=CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                    read.CancelAfter(TimeSpan.FromMilliseconds(900));
                    using var client=Client(pipe.SafePipeHandle,path,sid,session,registered,out uint pid);
                    if(client is null||!scope.Enabled)continue;
                    byte[]? bytes=await ContactPipeProtocol.ReadFrame(pipe,read.Token);
                    long now=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                    if(bytes is null||ContactPipeProtocol.Parse(bytes,now) is not { } request)continue;
                    foreach(var old in replay.Where(x=>x.Value<now-20_000).Select(x=>x.Key).ToArray())replay.Remove(old);
                    if(replay.Count>=64||!replay.TryAdd(request.Id,now))continue;
                    if(!SameProcess(pipe.SafePipeHandle,client,pid))continue;
                    var before=scope.State();
                    using var query=CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                    query.CancelAfter(TimeSpan.FromSeconds(8.5));
                    var data=await scope.Submit(request.Query,query.Token);
                    if(cancellation.IsCancellationRequested||!SameProcess(pipe.SafePipeHandle,client,pid))continue;
                    var after=scope.State();
                    if(data.Status=="ok"&&(!after.Ready||before.ViewRevision!=after.ViewRevision))data=new("unavailable");
                    using var write=CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                    write.CancelAfter(TimeSpan.FromMilliseconds(750));
                    await pipe.WriteAsync(ContactPipeProtocol.Reply(request.Id,data),write.Token);
                    await pipe.FlushAsync(write.Token);
                    // Give the client time to consume the frame and re-check this pipe's server identity.
                    // EOF or the first unexpected byte closes the session; no second request is accepted.
                    using var drain=CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                    drain.CancelAfter(TimeSpan.FromMilliseconds(650));
                    await pipe.ReadExactlyAsync(new byte[1],drain.Token);
                }catch(Exception e)when(e is IOException or UnauthorizedAccessException or OperationCanceledException or InvalidOperationException){}
                finally{
                    if(pipe.IsConnected)try{pipe.Disconnect();}catch(IOException){}
                }
            }
        }catch(Exception e)when(e is IOException or UnauthorizedAccessException or OperationCanceledException or InvalidOperationException or
            System.ComponentModel.Win32Exception or ArgumentException or CryptographicException){}
        finally{initialized.TrySetResult(false);}
    }

    static NamedPipeServerStream? Create(string leaf,string sid){
        if(!ConvertStringSecurityDescriptorToSecurityDescriptor("D:P(A;;GA;;;SY)(A;;GRGW;;;"+sid+")",1,out nint raw,out _))return null;
        try{
            var security=new SecurityAttributes{Length=Marshal.SizeOf<SecurityAttributes>(),Descriptor=raw,Inherit=0};
            var handle=CreateNamedPipe(@"\\.\pipe\"+leaf,Duplex|FirstInstance|Overlapped,RejectRemoteClients,1,8196,516,0,ref security);
            if(handle.IsInvalid){handle.Dispose();return null;}
            try{return new NamedPipeServerStream(PipeDirection.InOut,true,false,handle);}
            catch{handle.Dispose();throw;}
        }finally{LocalFree(raw);}
    }
    static SafeProcessHandle? Client(SafePipeHandle pipe,string expected,string sid,uint session,long registered,out uint pid){
        pid=0;
        if(!GetNamedPipeClientProcessId(pipe,out uint remote)||!ProcessIdToSessionId(remote,out uint clientSession)||clientSession!=session)return null;
        var process=OpenProcess(0x1000,false,remote);
        try{
            if(process.IsInvalid||!SameProcess(pipe,process,remote)||!GetProcessTimes(process,out long birth,out _,out _,out _)||birth<registered)return null;
            var name=new StringBuilder(32768);uint nameLength=(uint)name.Capacity;
            if(!QueryFullProcessImageName(process,0,name,ref nameLength)||!string.Equals(name.ToString(),expected,StringComparison.OrdinalIgnoreCase)||
                !OpenProcessToken(process,0x8,out var token))return null;
            using(token)
            using(var identity=new WindowsIdentity(token.DangerousGetHandle()))
                if(identity.User?.Value!=sid)return null;
            pid=remote;
            return process;
        }finally{if(pid==0)process.Dispose();}
    }
    static bool SameProcess(SafePipeHandle pipe,SafeProcessHandle process,uint pid)=>
        GetNamedPipeClientProcessId(pipe,out uint actual)&&pid==actual&&GetExitCodeProcess(process,out uint code)&&code==259;
    [StructLayout(LayoutKind.Sequential)]struct SecurityAttributes{public int Length;public nint Descriptor;public int Inherit;}
    [DllImport("advapi32.dll",EntryPoint="ConvertStringSecurityDescriptorToSecurityDescriptorW",CharSet=CharSet.Unicode)]
    [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool ConvertStringSecurityDescriptorToSecurityDescriptor(string text,uint revision,out nint descriptor,out uint size);
    [DllImport("kernel32.dll",EntryPoint="CreateNamedPipeW",CharSet=CharSet.Unicode,SetLastError=true)]
    static extern SafePipeHandle CreateNamedPipe(string name,uint openMode,uint pipeMode,uint instances,uint outSize,uint inSize,uint timeout,ref SecurityAttributes attributes);
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool GetNamedPipeClientProcessId(SafePipeHandle pipe,out uint pid);
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool ProcessIdToSessionId(uint process,out uint session);
    [DllImport("kernel32.dll")] static extern SafeProcessHandle OpenProcess(uint desired,[MarshalAs(UnmanagedType.Bool)]bool inherit,uint process);
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool GetExitCodeProcess(SafeProcessHandle process,out uint code);
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool GetProcessTimes(SafeProcessHandle process,out long birth,out long death,out long kernel,out long user);
    [DllImport("kernel32.dll",EntryPoint="QueryFullProcessImageNameW",CharSet=CharSet.Unicode)]
    [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool QueryFullProcessImageName(SafeProcessHandle process,uint mode,StringBuilder path,ref uint size);
    [DllImport("advapi32.dll")] [return:MarshalAs(UnmanagedType.Bool)]
    static extern bool OpenProcessToken(SafeProcessHandle process,uint access,out SafeAccessTokenHandle token);
    [DllImport("kernel32.dll")]static extern nint LocalFree(nint handle);
}

