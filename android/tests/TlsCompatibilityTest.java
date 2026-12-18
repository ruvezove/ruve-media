package dev.ruve.media;

import org.conscrypt.Conscrypt;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import javax.net.ssl.*;

public final class TlsCompatibilityTest {
    private static final String HOST="127.0.0.1";
    private static void check(boolean result,String label){
        if(!result)throw new AssertionError(label);
        System.out.println("PASS "+label);
    }
    private static void handshake(Path fixtures,String name,String failure,boolean wrongPin)throws Exception {
        var store=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(fixtures.resolve(name+".p12"))){store.load(in,"fixture".toCharArray());}
        var alias=store.aliases().nextElement();
        var pin=java.util.HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(store.getCertificate(alias).getEncoded()));
        if(wrongPin)pin=(pin.startsWith("A")?"B":"A")+pin.substring(1);
        int port;
        try(var listener=new ServerSocket(0,1,InetAddress.getByName(HOST))){port=listener.getLocalPort();}
        var process=new ProcessBuilder(System.getenv("DOTNET"),System.getenv("TEST_DLL"),"--serve-tls",fixtures.resolve(name+".p12").toString(),String.valueOf(port))
            .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        if(!"ready".equals(process.inputReader().readLine())){
            process.destroyForcibly();throw new AssertionError("Kestrel fixture did not start");
        }
        HttpsURLConnection client=null;
        try{
            client=(HttpsURLConnection)new URI("https://"+HOST+":"+port+"/probe").toURL().openConnection(Proxy.NO_PROXY);
            client.setSSLSocketFactory(Connection.tlsFor(HOST,pin));
            client.setConnectTimeout(2500);client.setReadTimeout(4000);client.setInstanceFollowRedirects(false);
            int status=client.getResponseCode();
            check(failure==null&&status==200&&new org.json.JSONObject(new String(client.getInputStream().readAllBytes())).getInt("protocol")==2,
                "conscrypt HTTPS through exact DER pin and built-in IP hostname check");
        }catch(SSLException ex){
            if(failure==null)throw ex;
            for(Throwable c=ex;c!=null;c=c.getCause()){
                if(c.getClass().getSimpleName().equals(failure)||c.getMessage()!=null&&c.getMessage().contains(failure)){
                    check(true,name+" rejected: "+failure);return;
                }
            }
            throw new AssertionError(name+" expected "+failure,ex);
        }finally{
            if(client!=null)client.disconnect();
            process.getOutputStream().close();if(!process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS))process.destroyForcibly();
        }
    }
    public static void main(String[] args)throws Exception{
        Path fixtures=Path.of(args[0]);
        var p=Conscrypt.newProvider();
        Security.insertProviderAt(p,1);
        check(SSLContext.getInstance("TLS").getProvider().equals(p),"Android-family Conscrypt TLS provider active");
        handshake(fixtures,"good",null,false);
        handshake(fixtures,"good","RM-TLS-PIN",true);
        handshake(fixtures,"legacy","RM-TLS-IP-SAN",false);
        handshake(fixtures,"wrong-ip","RM-TLS-IP-SAN",false);
        handshake(fixtures,"expired","CertificateExpiredException",false);
        handshake(fixtures,"future","CertificateNotYetValidException",false);
        var manual=PairCode.manual("192.168.20.5","ab:cd:".repeat(15)+"ab:cd","A".repeat(32));
        check(manual.pin.equals("ABCD".repeat(16))&&manual.scope.equals("lan"),"manual complete DER pin parsed securely");
        try{ PairCode.manual("8.8.8.8","AF".repeat(32),"A".repeat(32));throw new AssertionError(); }
        catch(java.io.IOException expected){check(true,"manual rejects external addresses");}
        try{ PairCode.manual("192.168.20.5","123456","A".repeat(32));throw new AssertionError(); }
        catch(java.io.IOException expected){check(true,"short digits cannot replace pin");}
    }
}
