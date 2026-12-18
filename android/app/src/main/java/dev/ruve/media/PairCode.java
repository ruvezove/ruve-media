package dev.ruve.media;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONObject;

final class PairCode {
    static final Pattern PIN=Pattern.compile("[A-Fa-f0-9]{64}");
    static final int PORT=47761;
    static final String LOOPBACK="127.0.0.1";
    final String host,pin,secret,scope;
    final int prefix,port;
    final long expires;
    private PairCode(String host,String pin,String secret,String scope,int prefix,int port,long expires){
        this.host=host;this.pin=pin;this.secret=secret;this.scope=scope;this.prefix=prefix;this.port=port;this.expires=expires;
    }
    static PairCode parse(String raw) throws IOException{
        if(raw==null || !raw.trim().matches("RM1\\.[A-Za-z0-9_-]{30,512}"))
            throw new IOException("Это не код Ruve Media. Покажи QR в новом окне Windows.");
        try{
            JSONObject json=new JSONObject(new String(Base64.getUrlDecoder().decode(raw.trim().substring(4)),StandardCharsets.UTF_8));
            String host=json.getString("host"),pin=json.getString("pin"),code=json.getString("code");
            Object port=json.get("port");
            if(!(port instanceof Number)||((Number)port).doubleValue()!=PORT||
                !PIN.matcher(pin).matches()||!code.matches("[A-Za-z0-9_-]{32}"))
                throw new IOException("QR Ruve Media повреждён.");
            int[] ip=address(host);
            if(ip==null || !allowedAddress(host)&&!LOOPBACK.equals(host))throw new IOException("QR отклонён: адрес не из локальной сети или Tailscale.");
            String expected=LOOPBACK.equals(host)?"bluetooth":tailnet(ip)?"tailscale":"lan";
            String scope=json.optString("scope",LOOPBACK.equals(host)?"":expected);
            int prefix=json.optInt("prefix",tailnet(ip)?10:0);
            long expires=json.optLong("exp",0);
            if(!expected.equals(scope)||"bluetooth".equals(scope)&&prefix!=8||"tailscale".equals(scope)&&prefix!=10||"lan".equals(scope)&&prefix!=0&&(prefix<8||prefix>30)||expires<0)
                throw new IOException("QR отклонён: адрес и тип сети не совпадают.");
            return new PairCode(host,pin.toUpperCase(Locale.ROOT),code,scope,prefix,PORT,expires);
        }catch(IOException e){throw e;}
        catch(Exception e){throw new IOException("QR Ruve Media повреждён. Создай новый код на ПК.");}
    }
    static PairCode manual(String host,String pin,String secret) throws IOException {
        host=host.trim();pin=pin.replaceAll("[ :\\-]","");secret=secret.trim();
        if(!allowedAddress(host))throw new IOException("Введи IPv4 из окна Ruve Media: адрес локальной сети или Tailscale.");
        if(!PIN.matcher(pin).matches())throw new IOException("Нужен полный SHA‑256 отпечаток из окна ПК: 64 символа 0–9, A–F.");
        if(!secret.matches("[A-Za-z0-9_-]{32}"))throw new IOException("Нужен одноразовый код из окна ПК: 32 символа с учётом регистра.");
        boolean tail=isTailnet(host);
        return new PairCode(host,pin.toUpperCase(Locale.ROOT),secret,tail?"tailscale":"lan",tail?10:0,PORT,0);
    }
    static boolean expired(long deadline,long serverNow){return deadline>0&&serverNow>=deadline;}
    static int[] address(String host){
        if(host==null||!host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}"))return null;
        String[] p=host.split("\\.");int[] a=new int[4];
        for(int i=0;i<4;i++){a[i]=Integer.parseInt(p[i]);if(a[i]>255)return null;}
        return a;
    }
    static boolean allowedAddress(String host){
        int[] a=address(host);
        return a!=null&&(a[0]==10||a[0]==192&&a[1]==168||a[0]==172&&a[1]>=16&&a[1]<=31||tailnet(a));
    }
    static boolean isTailnet(String host){int[] a=address(host);return a!=null&&tailnet(a);}
    private static boolean tailnet(int[] a){return a[0]==100&&a[1]>=64&&a[1]<=127;}
    static boolean sameSubnet(String pc,String phone,int prefix){
        int[] a=address(pc),b=address(phone);
        if(a==null||b==null||prefix<1||prefix>32)return false;
        for(int i=0,remain=prefix; i<4&&remain>0; i++,remain-=8){
            int mask=remain>=8?255:(255<<(8-remain))&255;
            if((a[i]&mask)!=(b[i]&mask))return false;
        }
        return true;
    }
    boolean bluetooth(){return "bluetooth".equals(scope);}
    String label(){return bluetooth()?"Bluetooth":"tailscale".equals(scope)?"Tailscale":"Локальная сеть";}
}
