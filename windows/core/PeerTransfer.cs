using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace Ruve.Media;

public sealed record TextOffer(string Id,string Text);
public sealed record FileOffer(string Id,string Name,long Size,string Sha256,string Status);
public sealed record FileQueue(FileOffer? Outgoing,FileOffer? Incoming,long MaxFileBytes);
public interface IFileSink:IDisposable
{
    Stream Open();
    void Commit();
}

public sealed class PeerTransfer : IDisposable
{
    public const int TextLimit=32*1024;
    public const long NetworkFileLimit=64L*1024*1024, BluetoothFileLimit=4L*1024*1024;
    readonly object gate=new();
    readonly Timer sweeper;
    readonly TimeProvider clock;
    readonly long maxBytes;
    long clipboardEpoch,filesEpoch;
    CancellationTokenSource filePermit=new();
    bool clipboard,files,disposed;
    TextOffer? textIn,textOut;
    DateTimeOffset inUntil,outUntil;
    Inbound? input;
    Outbound? output;
    public PeerTransfer(long maxBytes,TimeProvider? timer=null){
        this.maxBytes=maxBytes;clock=timer??TimeProvider.System;
        sweeper=new(_=>{lock(gate)Expire();},null,TimeSpan.FromSeconds(15),TimeSpan.FromSeconds(15));
    }
    sealed class Inbound(FileOffer row,DateTimeOffset until){
        internal FileOffer Row=row;
        internal IFileSink? Target;
        internal readonly CancellationTokenSource Cancel=new();
        internal DateTimeOffset Until=until;
        internal bool Running;
    }
    sealed class Outbound(FileOffer row,Stream file,DateTimeOffset until){
        internal FileOffer Row=row;
        internal readonly Stream File=file;
        internal readonly CancellationTokenSource Cancel=new();
        internal DateTimeOffset Until=until;
        internal bool Running;
    }
    static string Id()=>Guid.NewGuid().ToString("N");
    static bool Hex(char c)=>c is >= '0' and <= '9' or >= 'a' and <= 'f';
    public static bool ValidId(string? s)=>s is {Length:32}&&s.All(Hex);
    public static bool ValidSha(string? s)=>s is {Length:64}&&s.All(Hex);
    static readonly UTF8Encoding StrictUtf8=new(false,true);
    public static bool ValidText(string? text){
        if(string.IsNullOrEmpty(text)||text.Length>TextLimit||text.Contains((char)0))return false;
        try{return StrictUtf8.GetByteCount(text)<=TextLimit;}catch(EncoderFallbackException){return false;}
    }
    public static bool ValidName(string? name){
        if(name is not {Length:>0 and <=120}||name[0] is '.' or ' '||name[^1] is '.' or ' '||
           name.EnumerateRunes().Any(c=>Rune.GetUnicodeCategory(c) is UnicodeCategory.Control or UnicodeCategory.Format)||
           name.Any(c=>"<>:/\\|?*\"".Contains(c)))return false;
        string stem=name.Split('.')[0].TrimEnd().ToUpperInvariant();
        if(stem is "CON" or "PRN" or "AUX" or "NUL" or "CONIN$" or "CONOUT$" or "CLOCK$")return false;
        if(stem.Length==4&&(stem.StartsWith("COM",StringComparison.Ordinal)||stem.StartsWith("LPT",StringComparison.Ordinal))&&
           "0123456789¹²³".Contains(stem[3]))return false;
        try{return StrictUtf8.GetByteCount(name)<=240;}catch(EncoderFallbackException){return false;}
    }
    bool ValidSize(long size)=>size>=0&&size<=maxBytes;
    public long FileMaxBytes=>maxBytes;
    public bool ClipboardEnabled{get{lock(gate)return !disposed&&clipboard;}}
    public bool FilesEnabled{get{lock(gate)return !disposed&&files;}}
    public long FileEpoch{get{lock(gate)return filesEpoch;}}
    public long ClipboardEpoch{get{lock(gate)return clipboardEpoch;}}
    public CancellationToken FilePermission(long epoch){
        lock(gate)return files&&!disposed&&filesEpoch==epoch?filePermit.Token:new CancellationToken(true);
    }
    public void SetPermissions(bool allowText,bool allowFiles){
        lock(gate){
            if(disposed)return;
            if(clipboard!=allowText){clipboard=allowText;clipboardEpoch++;textIn=null;textOut=null;}
            if(files!=allowFiles){
                files=allowFiles;filesEpoch++;filePermit.Cancel();filePermit.Dispose();filePermit=new();
                ClearInput();ClearOutput();
            }
        }
    }
    public bool OfferText(long expected,string text){
        lock(gate){
            if(!clipboard||disposed||clipboardEpoch!=expected||!ValidText(text))return false;
            textOut=new(Id(),text);outUntil=clock.GetUtcNow().AddSeconds(60);return true;
        }
    }
    public TextOffer? TakeText(){
        lock(gate){
            Expire();if(!clipboard||disposed)return null;
            var text=textOut;textOut=null;return text;
        }
    }
    public bool QueueText(string text){
        lock(gate){
            Expire();if(!clipboard||disposed||textIn is not null||!ValidText(text))return false;
            textIn=new(Id(),text);inUntil=clock.GetUtcNow().AddSeconds(60);return true;
        }
    }
    public TextOffer? PendingText(){lock(gate){Expire();return clipboard?textIn:null;}}
    public bool ApplyText(string id,Action<string> apply){
        lock(gate){
            Expire();if(!clipboard||disposed||textIn?.Id!=id)return false;
            apply(textIn.Text);textIn=null;return true;
        }
    }
    public void RejectText(string id){lock(gate)if(textIn?.Id==id)textIn=null;}
    public FileQueue Snapshot(){
        lock(gate){Expire();return files&&!disposed?new(output?.Row,input?.Row,maxBytes):new(null,null,maxBytes);}
    }
    public FileOffer? Incoming(string name,long size,string hash){
        lock(gate){
            Expire();
            if(!files||disposed||!ValidName(name)||!ValidSize(size)||!ValidSha(hash)||
               input?.Row.Status is "waiting" or "accepted" or "transferring")return null;
            ClearInput();var row=new FileOffer(Id(),name,size,hash,"waiting");
            input=new(row,clock.GetUtcNow().AddMinutes(2));return row;
        }
    }
    public bool Accept(string id,IFileSink chosen){
        lock(gate){
            Expire();
            if(!files||disposed||input is not {Row.Status:"waiting"} slot||slot.Row.Id!=id)return false;
            slot.Target=chosen;slot.Row=slot.Row with{Status="accepted"};slot.Until=clock.GetUtcNow().AddMinutes(2);
            return true;
        }
    }
    public bool OfferFile(long version,string name,long size,string hash,Stream staged){
        lock(gate){
            Expire();
            if(!files||disposed||filesEpoch!=version||!ValidName(name)||!ValidSize(size)||!ValidSha(hash)||
               !staged.CanRead||!staged.CanSeek||staged.Length!=size||output is { Running:true })return false;
            staged.Position=0;ClearOutput();
            output=new(new(Id(),name,size,hash,"waiting"),staged,clock.GetUtcNow().AddMinutes(2));return true;
        }
    }
    public bool Cancel(string id){
        lock(gate){
            Expire();
            if(!files||disposed)return false;
            if(input?.Row.Id==id){ClearInput();return true;}
            if(output?.Row.Id==id){ClearOutput();return true;}
            return false;
        }
    }
    public async Task<int> Upload(string id,long length,Stream from,CancellationToken aborted){
        Inbound slot;
        lock(gate){
            Expire();
            if(!files||disposed||input is not {Row.Status:"accepted",Target:not null} found||found.Row.Id!=id)return 409;
            if(found.Row.Size!=length)return 400;
            slot=found;slot.Running=true;slot.Row=slot.Row with{Status="transferring"};slot.Until=clock.GetUtcNow().AddSeconds(65);
        }
        int status=409;
        try{
            using var wait=CancellationTokenSource.CreateLinkedTokenSource(aborted,slot.Cancel.Token);
            wait.CancelAfter(TimeSpan.FromSeconds(60));
            string hash;
            using(var temp=slot.Target!.Open()){
                hash=await CopyExact(from,temp,slot.Row.Size,true,wait.Token).ConfigureAwait(false);
                await temp.FlushAsync(wait.Token);
            }
            if(!string.Equals(hash,slot.Row.Sha256,StringComparison.Ordinal))return status=422;
            lock(gate){
                if(!files||disposed||input!=slot||wait.IsCancellationRequested)return 409;
                slot.Target.Commit();status=200;return status;
            }
        }catch(Exception e)when(e is IOException or OperationCanceledException or UnauthorizedAccessException or InvalidOperationException){return 409;}
        finally{
            slot.Target?.Dispose();slot.Target=null;
            lock(gate){
                slot.Running=false;
                if(input==slot){slot.Row=slot.Row with{Status=status==200?"completed":"rejected"};slot.Until=clock.GetUtcNow().AddSeconds(60);}
                else slot.Cancel.Dispose();
            }
        }
    }
    public async Task<bool> Download(string id,Func<FileOffer,Stream,CancellationToken,Task> send,CancellationToken aborted){
        Outbound slot;
        lock(gate){
            Expire();if(!files||disposed||output is not {Running:false} found||found.Row.Id!=id)return false;
            slot=found;slot.Running=true;slot.Row=slot.Row with{Status="transferring"};slot.Until=clock.GetUtcNow().AddSeconds(65);
        }
        try{
            using var wait=CancellationTokenSource.CreateLinkedTokenSource(aborted,slot.Cancel.Token);
            wait.CancelAfter(TimeSpan.FromSeconds(60));
            wait.Token.ThrowIfCancellationRequested();
            await send(slot.Row,slot.File,wait.Token).ConfigureAwait(false);return true;
        }finally{
            lock(gate){if(output==slot)output=null;slot.File.Dispose();slot.Cancel.Dispose();}
        }
    }
    public static async Task<string> CopyExact(Stream from,Stream to,long length,bool enforceEnd,CancellationToken stop){
        byte[] bytes=new byte[65536];
        using var hash=IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        while(length>0){
            int n=await from.ReadAsync(bytes.AsMemory(0,(int)Math.Min(bytes.Length,length)),stop).ConfigureAwait(false);
            if(n==0)throw new EndOfStreamException();
            await to.WriteAsync(bytes.AsMemory(0,n),stop).ConfigureAwait(false);
            hash.AppendData(bytes,0,n);length-=n;
        }
        if(enforceEnd&&await from.ReadAsync(bytes.AsMemory(0,1),stop).ConfigureAwait(false)!=0)throw new IOException("Too many bytes");
        return Convert.ToHexString(hash.GetHashAndReset()).ToLowerInvariant();
    }
    void Expire(){
        var now=clock.GetUtcNow();
        if(textIn is not null&&now>=inUntil)textIn=null;
        if(textOut is not null&&now>=outUntil)textOut=null;
        if(input is not null&&now>=input.Until)ClearInput();
        if(output is not null&&now>=output.Until)ClearOutput();
    }
    void ClearInput(){
        var s=input;input=null;if(s is null)return;
        s.Cancel.Cancel();
        if(!s.Running){s.Target?.Dispose();s.Cancel.Dispose();}
    }
    void ClearOutput(){
        var s=output;output=null;if(s is null)return;
        s.Cancel.Cancel();
        if(!s.Running){s.File.Dispose();s.Cancel.Dispose();}
    }
    public void Dispose(){
        lock(gate){
            if(disposed)return;
            disposed=true;files=clipboard=false;filesEpoch++;clipboardEpoch++;textIn=textOut=null;
            sweeper.Dispose();filePermit.Cancel();filePermit.Dispose();ClearInput();ClearOutput();
        }
    }
}

