using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Ruve.Media;

// No user path travels over the API. Only Windows picker-selected paths are seen here.
sealed class TransferPath : IDisposable
{
    readonly List<SafeFileHandle> ancestors=[];
    const uint ReadAttributes=0x80, OpenReparse=0x00200000, DirectoryOpen=0x02000000;
    const uint BlockedFlags=0x40|0x400|0x1000;
    public string File {get;}
    public TransferPath(string chosen)
    {
        File=Path.GetFullPath(chosen);
        if(File.Length<4||!char.IsAsciiLetter(File[0])||File[1]!=':'||File[2]!=Path.DirectorySeparatorChar||
            File.IndexOf(':',2)>=0||!string.Equals(File,chosen,StringComparison.OrdinalIgnoreCase)||
            new DriveInfo(Path.GetPathRoot(File)!).DriveType is not(DriveType.Fixed or DriveType.Removable)||
            !PeerTransfer.ValidName(Path.GetFileName(File)))throw new IOException("Excluded path");
        try{
            var paths=new List<string>();
            for(string? folder=Path.GetDirectoryName(File);folder is not null;folder=Path.GetDirectoryName(folder))paths.Add(folder);
            foreach(string folder in Enumerable.Reverse(paths)){
                // No FILE_SHARE_DELETE: every checked directory stays anchored through staging/commit.
                var root=Open(folder,ReadAttributes,3,3,OpenReparse|DirectoryOpen);
                if(root.IsInvalid||!Attributes(root,out uint attrs)||(attrs&BlockedFlags)!=0||(attrs&0x10)==0){
                    root.Dispose();throw new IOException("Excluded directory");
                }
                ancestors.Add(root);
            }
        }catch{Dispose();throw;}
    }
    public FileStream ReadExact(){
        var h=Open(File,0x80000000,1,3,OpenReparse|0x40000000|0x08000000);
        try{
            if(h.IsInvalid||!Attributes(h,out uint attrs)||(attrs&(BlockedFlags|0x10))!=0||GetFileType(h)!=1)
                throw new IOException("Excluded file");
            return new FileStream(h,FileAccess.Read,65536,true);
        }catch{h.Dispose();throw;}
    }
    public void Dispose(){foreach(var handle in ancestors)handle.Dispose();ancestors.Clear();}
    static bool Attributes(SafeFileHandle h,out uint attrs){
        bool ok=GetFileInformationByHandleEx(h,9,out var data,8);attrs=data.Attributes;return ok;
    }
    [StructLayout(LayoutKind.Sequential)]struct Tag{public uint Attributes,ReparseTag;}
    [DllImport("kernel32.dll",EntryPoint="CreateFileW",CharSet=CharSet.Unicode,SetLastError=true)]
    static extern SafeFileHandle CreateFile(string path,uint access,uint share,nint security,uint create,uint flags,nint template);
    static SafeFileHandle Open(string path,uint access,uint share,uint create,uint flags)=>CreateFile(path,access,share,0,create,flags,0);
    [DllImport("kernel32.dll",SetLastError=true)]
    static extern bool GetFileInformationByHandleEx(SafeFileHandle file,int type,out Tag value,uint length);
    [DllImport("kernel32.dll")] static extern uint GetFileType(SafeFileHandle h);
}

sealed class TransferDestination : IFileSink
{
    readonly TransferPath path;
    string? temp;
    bool opened, committed;
    public TransferDestination(string selected){
        path=new(selected);
        try{if(File.Exists(path.File)||Directory.Exists(path.File))throw new IOException("Destination exists");}
        catch{path.Dispose();throw;}
    }
    public Stream Open(){
        if(opened)throw new IOException("Already opened");
        opened=true;
        string name=Path.Combine(Path.GetDirectoryName(path.File)!,$".ruvemedia-{Guid.NewGuid():N}.part");
        var stream=new FileStream(name,FileMode.CreateNew,FileAccess.Write,FileShare.None,65536,
            FileOptions.Asynchronous|FileOptions.SequentialScan);
        temp=name;return stream;
    }
    public void Commit(){
        if(temp is null||committed)throw new IOException("No transfer file");
        File.Move(temp,path.File,false);
        committed=true;temp=null;
    }
    public void Dispose(){
        try{if(temp is { } part)File.Delete(part);}
        catch(Exception e)when(e is IOException or UnauthorizedAccessException){}
        finally{temp=null;path.Dispose();}
    }
}

static class TransferStage
{
    public static async Task<bool> Offer(PeerTransfer peer,long expected,string selected,CancellationToken stop){
        using var permission=CancellationTokenSource.CreateLinkedTokenSource(stop,peer.FilePermission(expected));
        stop=permission.Token;
        stop.ThrowIfCancellationRequested();
        using var guard=new TransferPath(selected);
        using var input=guard.ReadExact();
        long size=input.Length;
        if(size<0||size>peer.FileMaxBytes)return false;
        // Private per-user temporary cache, open exclusively and delete on the last handle close.
        string area=Path.Combine(Path.GetTempPath(),$"RuveTransfer-{Guid.NewGuid():N}.part");
        FileStream? staged=new(area,FileMode.CreateNew,FileAccess.ReadWrite,FileShare.None,65536,
            FileOptions.Asynchronous|FileOptions.SequentialScan|FileOptions.DeleteOnClose);
        try{
            string hash=await PeerTransfer.CopyExact(input,staged,size,true,stop);
            await staged.FlushAsync(stop);
            if(stop.IsCancellationRequested||!peer.OfferFile(expected,Path.GetFileName(selected),size,hash,staged))return false;
            staged=null;return true;
        }finally{staged?.Dispose();}
    }
}

