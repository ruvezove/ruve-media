package dev.ruve.media;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
public final class BluetoothCodeTest{
    static String qr(String host,String scope,int prefix){
        String value="{\"host\":\""+host+"\",\"scope\":\""+scope+"\",\"prefix\":"+prefix+",\"port\":47761,\"code\":\""+"A".repeat(32)+"\",\"pin\":\""+"A".repeat(64)+"\"}";
        return "RM1."+Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
    static void reject(String host,String scope,int prefix)throws Exception{
        try{PairCode.parse(qr(host,scope,prefix));throw new AssertionError(host+scope);}catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        if(!PairCode.parse(qr("127.0.0.1","bluetooth",8)).bluetooth())throw new AssertionError();
        reject("127.0.0.1","lan",8);
        reject("127.0.0.2","bluetooth",8);
        reject("192.168.1.2","bluetooth",8);
        reject("127.0.0.1","bluetooth",10);
        if(!PairCode.isTailnet(PairCode.parse(qr("100.104.33.12","tailscale",10)).host))throw new AssertionError();
        System.out.println("6 Bluetooth/Tailscale route checks passed");
    }
}
