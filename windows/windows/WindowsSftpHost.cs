using System.Diagnostics;
using System.Net;
using System.Reflection;
using System.Security.Cryptography;
using System.Text.Json;

namespace Ruve.Media;

sealed class WindowsSftpHost(Func<byte[]> hostKey):ISftpHost
{
    static readonly string? Digest=typeof(WindowsSftpHost).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>()
        .FirstOrDefault(a=>a.Key=="RuveSftpSha256")?.Value;
    static string Helper=>Path.Combine(AppContext.BaseDirectory,"RuveSftp.exe");
    public bool Supported=>Digest is {Length:64}&&Digest.All(char.IsAsciiHexDigit)&&File.Exists(Helper);
    static TransferPath Folder(string name){
        if(string.IsNullOrEmpty(name)||!Path.IsPathFullyQualified(name))throw new IOException();
        string folder=Path.TrimEndingDirectorySeparator(name);
        if(folder.Length<=3||!string.Equals(folder,Path.GetFullPath(folder),StringComparison.Ordinal))throw new IOException();
        return new TransferPath(Path.Combine(folder,"RuveSftpAnchor"));
    }
    public void ValidateFolder(string folder){using var anchor=Folder(folder);}
    public Task<ISftpEndpoint> Start(IPAddress bind,IPAddress peer,IReadOnlyList<string> folders,string publicKey,DateTimeOffset expires,CancellationToken stop)=>
        Task.Run(()=>Launch(bind,peer,folders,publicKey,expires,stop),stop);

    async Task<ISftpEndpoint> Launch(IPAddress bind,IPAddress peer,IReadOnlyList<string> folders,string publicKey,DateTimeOffset expires,CancellationToken stop){
        if(!Supported)throw new IOException();
        List<TransferPath> anchors=[];
        Process? proc=null;
        try{
            foreach(var folder in folders)anchors.Add(Folder(folder));
            using var localProof=new TransferPath(Helper);
            using var trustedFile=localProof.ReadExact();
            var digest=await SHA256.HashDataAsync(trustedFile,stop).ConfigureAwait(false);
            if(!CryptographicOperations.FixedTimeEquals(digest,Convert.FromHexString(Digest!)))throw new IOException();
            var start=new ProcessStartInfo(Helper){
                UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardInput=true,
                RedirectStandardError=true,WorkingDirectory=AppContext.BaseDirectory
            };
            byte[] key=hostKey();
            byte[] args;
            try{
                args=JsonSerializer.SerializeToUtf8Bytes(new {bindIp=bind.ToString(),peerIp=peer.ToString(),
                    hostKeyPkcs8Base64=Convert.ToBase64String(key),publicKey,expiresUnixMs=expires.ToUnixTimeMilliseconds(),
                    roots=folders.Select(Path.TrimEndingDirectorySeparator).ToArray()});
            }finally{CryptographicOperations.ZeroMemory(key);}
            try{
                stop.ThrowIfCancellationRequested();
                proc=Process.Start(start)??throw new IOException();
                using var limit=CancellationTokenSource.CreateLinkedTokenSource(stop);
                limit.CancelAfter(TimeSpan.FromSeconds(5));
                var input=proc.StandardInput.BaseStream;
                await input.WriteAsync(args,limit.Token).ConfigureAwait(false);
                await input.WriteAsync(new byte[]{10},limit.Token).ConfigureAwait(false);
                await input.FlushAsync(limit.Token).ConfigureAwait(false);
                byte[] reply=new byte[192];
                int count=0;
                var output=proc.StandardOutput.BaseStream;
                for(;count<reply.Length;count++){
                    if(await output.ReadAsync(reply.AsMemory(count,1),limit.Token).ConfigureAwait(false)!=1)throw new IOException();
                    if(reply[count]==10)break;
                }
                if(count==reply.Length)throw new IOException();
                using var result=JsonDocument.Parse(reply.AsMemory(0,count));
                var json=result.RootElement;
                var pin=json.GetProperty("hostKeySha256").GetString();
                if(json.GetProperty("port").GetInt32()!=47762||pin is not {Length:50}||!pin.StartsWith("SHA256:",StringComparison.Ordinal)||
                   !pin[7..].All(c=>char.IsAsciiLetterOrDigit(c)||c is '+' or '/'))throw new IOException();
                stop.ThrowIfCancellationRequested();
                var child=new Child(proc,pin,anchors);
                proc=null;anchors=[];
                return child;
            }finally{CryptographicOperations.ZeroMemory(args);}
        }catch(Exception e)when(e is JsonException or KeyNotFoundException or FormatException){throw new IOException("Invalid SFTP helper startup");}
        finally{if(proc!=null)Close(proc);foreach(var anchor in anchors)anchor.Dispose();}
    }
    static void Close(Process child){
        try{child.StandardInput.Close();}
        catch(Exception e)when(e is IOException or InvalidOperationException){}
        try{if(!child.HasExited)child.Kill();}
        catch(Exception e)when(e is InvalidOperationException or System.ComponentModel.Win32Exception){}
        finally{child.Dispose();}
    }
    sealed class Child(Process process,string pin,List<TransferPath> anchors):ISftpEndpoint{
        public string HostKeySha256=>pin;
        public bool Alive=>!process.HasExited;
        public void Dispose(){try{Close(process);}finally{foreach(var anchor in anchors)anchor.Dispose();}}
    }
}

