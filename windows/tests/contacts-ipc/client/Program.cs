using System.Buffers.Binary;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using Microsoft.Win32.SafeHandles;

var leaf=Environment.GetEnvironmentVariable("RUVE_CONTACTS_FIXTURE_PIPE");
var query=Environment.GetEnvironmentVariable("RUVE_CONTACTS_FIXTURE_QUERY");
if(leaf is null||!leaf.StartsWith("RuveMedia.YASBContacts.Test.",StringComparison.Ordinal)||query!="Мария Тест"||
    !uint.TryParse(Environment.GetEnvironmentVariable("RUVE_CONTACTS_FIXTURE_PID"),out uint expected))return 2;
using var pipe=new NamedPipeClientStream(".",leaf,PipeDirection.InOut,PipeOptions.Asynchronous,TokenImpersonationLevel.Identification);
using var limit=new CancellationTokenSource(TimeSpan.FromSeconds(8));
await pipe.ConnectAsync(1800,limit.Token);
if(!Native.GetNamedPipeServerProcessId(pipe.SafePipeHandle,out uint actual)||actual!=expected)return 3;
var data=JsonSerializer.SerializeToUtf8Bytes(new{v=1,id=Guid.NewGuid().ToString("N"),kind="contacts.search",query,issuedAtUnixMs=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()});
byte[] header=new byte[4];
BinaryPrimitives.WriteInt32LittleEndian(header,data.Length);
await pipe.WriteAsync(header,limit.Token);await pipe.WriteAsync(data,limit.Token);await pipe.FlushAsync(limit.Token);
await pipe.ReadExactlyAsync(header,limit.Token);int size=BinaryPrimitives.ReadInt32LittleEndian(header);
if(size is <1 or >8192)return 4;
byte[] reply=new byte[size];await pipe.ReadExactlyAsync(reply,limit.Token);
Console.OutputEncoding=new UTF8Encoding(false);
Console.WriteLine(Encoding.UTF8.GetString(reply));
return 0;
static class Native{
    [DllImport("kernel32.dll")] [return:MarshalAs(UnmanagedType.Bool)]
    public static extern bool GetNamedPipeServerProcessId(SafePipeHandle pipe,out uint pid);
}

