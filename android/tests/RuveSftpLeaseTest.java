package dev.ruve.media;
import java.io.IOException;
import org.json.JSONObject;
public final class RuveSftpLeaseTest {
    static int count;
    static void yes(boolean test){count++;if(!test)throw new AssertionError("test "+count);}
    static void denies(JSONObject candidate,long now)throws Exception{
        try{RuveSftp.verifyLease(candidate,"192.168.1.23",now,20_000);throw new AssertionError("bad lease accepted");}
        catch(IOException ok){count++;}
    }
    public static void main(String[] args)throws Exception{
        final long now=1_800_000_000_000L;
        final JSONObject valid=new JSONObject().put("host","192.168.1.23").put("port",47762)
            .put("username","ruvemedia").put("expiresUnixMs",now+600_000).put("hostKeySha256","SHA256:"+"A".repeat(43));
        RuveSftp.Lease checked=RuveSftp.verifyLease(valid,"192.168.1.23",now,20_000);
        yes(checked.host.equals("192.168.1.23")&&checked.expiresAt==620_000);
        for(String host:new String[]{"127.0.0.1","192.168.1.24","evil.invalid","100.77.0.1"})
            denies(new JSONObject(valid.toString()).put("host",host),now);
        denies(new JSONObject(valid.toString()).put("port",22),now);
        denies(new JSONObject(valid.toString()).put("expiresUnixMs",now),now);
        denies(new JSONObject(valid.toString()).put("expiresUnixMs",now+601_000),now);
        denies(new JSONObject(valid.toString()).put("username","guest"),now);
        denies(new JSONObject(valid.toString()).put("hostKeySha256","MD5:ignored"),now);
        yes(RuveSftp.verifyLease(new JSONObject(valid.toString()).put("host","100.77.0.1"),"100.77.0.1",now,100).expiresAt==600_100);
        for(String good:new String[]{"/","/export","/export/music.flac","/export/Русский.txt"})yes(RuveSftp.validPath(good));
        for(String bad:new String[]{"","x","/../x","/x/../y","/x/./y","/x//y","/x:a","/CON","/NUL.txt","/LPT¹.txt","/x.","/x ","/x\\y","/x?y"})yes(!RuveSftp.validPath(bad));
        System.out.println(count+" host, lease expiry, LAN/Tailscale and raw path boundary checks passed");
    }
}
