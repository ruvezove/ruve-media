using System.Runtime.InteropServices;
using System.Text;

namespace Ruve.Media;

static class PrivateTransferClipboard
{
    // Affects this item only; never changes the owner's Windows History/Cloud Clipboard preferences.
    internal const string ExclusionFormat="ExcludeClipboardContentFromMonitorProcessing";
    internal static byte[] TextPayload(string text)=>Encoding.Unicode.GetBytes(text+char.MinValue);
    public static void Apply(nint owner,string text){
        if(owner==0||!PeerTransfer.ValidText(text))throw new ExternalException("No valid clipboard owner or text.");
        uint format=RegisterClipboardFormatW(ExclusionFormat);
        if(format==0)throw new ExternalException("Cannot protect clipboard item.");
        nint marker=0,value=0;
        bool opened=false;
        try{
            marker=GlobalData(new byte[]{1});
            value=GlobalData(TextPayload(text));
            opened=OpenClipboard(owner);
            if(!opened||!EmptyClipboard())throw new ExternalException("Clipboard unavailable.");
            // Install exclusion before plaintext. If exclusion cannot be installed, send no text.
            if(SetClipboardData(format,marker)==0)throw new ExternalException("Cannot protect clipboard item.");
            marker=0;
            if(SetClipboardData(13,value)==0)throw new ExternalException("Cannot set clipboard text.");
            value=0;
        }finally{
            if(opened)CloseClipboard();
            if(marker!=0)GlobalFree(marker);
            if(value!=0)GlobalFree(value);
        }
    }
    static nint GlobalData(byte[] bytes){
        nint handle=GlobalAlloc(0x42,(nuint)bytes.Length);
        if(handle==0)throw new ExternalException("Cannot allocate clipboard memory.");
        nint data=GlobalLock(handle);
        if(data==0){GlobalFree(handle);throw new ExternalException("Cannot lock clipboard memory.");}
        try{Marshal.Copy(bytes,0,data,bytes.Length);}
        finally{GlobalUnlock(handle);}
        return handle;
    }
    [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern uint RegisterClipboardFormatW(string name);
    [DllImport("user32.dll")] static extern bool OpenClipboard(nint owner);
    [DllImport("user32.dll")] static extern bool CloseClipboard();
    [DllImport("user32.dll")] static extern bool EmptyClipboard();
    [DllImport("user32.dll")] static extern nint SetClipboardData(uint format,nint memory);
    [DllImport("kernel32.dll")] static extern nint GlobalAlloc(uint flags,nuint length);
    [DllImport("kernel32.dll")] static extern nint GlobalLock(nint memory);
    [DllImport("kernel32.dll")] static extern bool GlobalUnlock(nint memory);
    [DllImport("kernel32.dll")] static extern nint GlobalFree(nint memory);
}

