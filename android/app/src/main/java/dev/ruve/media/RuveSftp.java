package dev.ruve.media;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.io.OutputStream;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import java.util.concurrent.*;
import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.common.*;
import net.schmizz.sshj.sftp.*;
import net.schmizz.sshj.transport.verification.*;
import net.schmizz.sshj.userauth.keyprovider.KeyProvider;
import org.json.JSONObject;
import com.hierynomus.sshj.sftp.RemoteResourceSelector;

/** Explicit-use only. Construct for one selected, authenticated PC and close on profile/route switch. */
final class RuveSftp implements AutoCloseable {
    static final int PORT=47762;
    static final String USER="ruvemedia";
    private static final long MAX_LEASE=600_000,MAX_BYTES=64L*1024*1024;
    private final Connection pair;
    private final SharedPreferences prefs;
    private final String alias;
    private final ScheduledExecutorService expiry=Executors.newSingleThreadScheduledExecutor();
    private volatile SSHClient active;
    private volatile boolean closed;
    private long generation=0;
    private static boolean scrubbed(String value,String regex){return value!=null&&value.matches(regex);}

    RuveSftp(Context context,String profileId,Connection pair)throws IOException{
        if(!scrubbed(profileId,"[a-f0-9-]{36}")||pair==null||pair.bluetooth!=null||pair.token==null||
            !PairCode.allowedAddress(pair.host)||PairCode.LOOPBACK.equals(pair.host))throw new IOException("SFTP needs a paired local or Tailscale PC");
        this.pair=pair;alias="ruve.sftp.ec."+profileId;
        prefs=context.getApplicationContext().getSharedPreferences("ruve.sftp",Context.MODE_PRIVATE);
    }
    static final class Lease {
        final String host,pin;final long expiresAt;
        Lease(String host,String pin,long expiresAt){this.host=host;this.pin=pin;this.expiresAt=expiresAt;}
    }
    static Lease verifyLease(JSONObject o,String approvedHost,long serverNow,long elapsed)throws IOException{
        String host=o.optString("host",""),pin=o.optString("hostKeySha256","");
        long until=o.optLong("expiresUnixMs",0);
        if(!host.equals(approvedHost)||!PairCode.allowedAddress(host)||o.optInt("port",-1)!=PORT||
           !USER.equals(o.optString("username",""))||!scrubbed(pin,"SHA256:[A-Za-z0-9+/]{43}")||
           serverNow<=0||until<=serverNow||until-serverNow>MAX_LEASE+999)
           throw new IOException("Unexpected SFTP lease");
        return new Lease(host,pin,elapsed+Math.min(MAX_LEASE,until-serverNow));
    }
    private void checkOpen()throws IOException{if(closed)throw new IOException("SFTP closed");}
    boolean enabled()throws Exception{
        checkOpen();
        try{return pair.sftpGet().optBoolean("enabled",false);}
        catch(Connection.Response e){if(e.status==404||e.status==405||e.status==501)return false;throw e;}
    }
    private KeyStore keys()throws Exception{KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);return store;}
    private KeyProvider identity(boolean create)throws Exception{
        synchronized(RuveSftp.class){
            checkOpen();KeyStore store=keys();
            if(create&&!store.containsAlias(alias)){
                KeyPairGenerator g=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
                g.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build());
                g.generateKeyPair();
            }
            PrivateKey priv=(PrivateKey)store.getKey(alias,null);
            PublicKey pub=store.getCertificate(alias)==null?null:store.getCertificate(alias).getPublicKey();
            if(priv==null||pub==null||priv.getEncoded()!=null||KeyType.fromKey(priv)!=KeyType.ECDSA256||KeyType.fromKey(pub)!=KeyType.ECDSA256)
                throw new GeneralSecurityException("SFTP key unavailable");
            return new KeyProvider(){public PrivateKey getPrivate(){return priv;}public PublicKey getPublic(){return pub;}
                public KeyType getType(){return KeyType.ECDSA256;}};
        }
    }
    String request()throws Exception{
        if(!enabled())throw new IOException("SFTP unavailable");
        KeyProvider key=identity(true);
        String publicKey="ecdsa-sha2-nistp256 "+Base64.getEncoder().encodeToString(
            new Buffer.PlainBuffer().putPublicKey(key.getPublic()).getCompactData());
        String requestId=pair.sftpPost("request",new JSONObject().put("publicKey",publicKey)).optString("requestId");
        if(!scrubbed(requestId,"[a-f0-9]{32}"))throw new IOException("Unexpected approval ID");
        return requestId;
    }
    Session connect(String requestId)throws Exception{
        checkOpen();
        if(!scrubbed(requestId,"[a-f0-9]{32}"))throw new IOException("Invalid SFTP approval ID");
        KeyProvider key=identity(false);
        JSONObject reply;
        try{reply=pair.sftpPost("lease",new JSONObject().put("requestId",requestId));}
        catch(Connection.Response e){if(e.status==409)return null;throw e;}
        Lease lease=verifyLease(reply,pair.host,pair.sftpServerNowMs(),SystemClock.elapsedRealtime());
        final SSHClient ssh;
        final long ticket;
        synchronized(this){
            checkOpen(); if(active!=null)throw new IOException("SFTP session already active");
            synchronized(RuveSftp.class){
                String saved=prefs.getString(alias,null);
                if(saved!=null&&!saved.equals(lease.pin))throw new IOException("SSH host key changed; approve reset on both devices");
                if(saved==null&&!prefs.edit().putString(alias,lease.pin).commit())throw new IOException("SSH pin not saved");
                SecurityUtils.setRegisterBouncyCastle(false);
                SftpEcKeyFactory.ensurePublicKeyDecoder();
                if(SecurityUtils.getSecurityProvider()!=null)throw new IOException("SSH signing provider unavailable");
            }
            ssh=new SSHClient(); ticket=++generation;active=ssh;
            expiry.schedule(()->expire(ticket,ssh),Math.max(1,lease.expiresAt-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
        }
        try{
            ssh.setConnectTimeout(4000);ssh.setTimeout(5000);
            HostKeyVerifier pin=FingerprintVerifier.getInstance(lease.pin);
            ssh.addHostKeyVerifier(new HostKeyVerifier(){
                public boolean verify(String h,int p,PublicKey k){return lease.host.equals(h)&&p==PORT&&pin.verify(h,p,k);}
                public List<String> findExistingAlgorithms(String h,int p){return Collections.emptyList();}
            });
            if(active!=ssh||closed)throw new IOException("SFTP lease closed");
            ssh.connect(lease.host,PORT);if(active!=ssh||closed)throw new IOException("SFTP lease closed");
            ssh.authPublickey(USER,key);
            if(active!=ssh||closed)throw new IOException("SFTP lease closed");
            return new Session(ssh.newSFTPClient(),ssh,lease.expiresAt,ticket);
        }catch(Exception e){expire(ticket,ssh);try{ssh.close();}catch(IOException ignored){}throw e;}
    }
    private void expire(long ticket,SSHClient ssh){
        synchronized(this){if(ticket!=generation||active!=ssh)return;active=null;generation++;}
        try{ssh.close();}catch(IOException ignored){}
    }
    boolean revoke()throws Exception{
        close();
        boolean revoked=pair.sftpPost("revoke",new JSONObject()).optBoolean("revoked",false);
        if(revoked)forgetLocalIdentity();
        return revoked;
    }
    void forgetLocalIdentity()throws Exception{
        close();
        synchronized(RuveSftp.class){
            KeyStore store=keys(); if(store.containsAlias(alias))store.deleteEntry(alias);
            if(!prefs.edit().remove(alias).commit())throw new IOException("SSH pin not removed");
        }
    }
    @Override public void close(){
        final SSHClient ssh;
        synchronized(this){if(closed)return;closed=true;ssh=active;active=null;generation++;}
        expiry.shutdownNow();if(ssh!=null)try{ssh.close();}catch(IOException ignored){}
    }
    static boolean validPath(String path){
        if("/".equals(path))return true;
        if(path==null||!path.startsWith("/")||path.length()>1024)return false;
        for(String part:path.substring(1).split("/",-1)){
            if(part.isEmpty()||part.length()>255||part.endsWith(" ")||part.endsWith(".")||
                part.matches(".*[\\\\:*?\"<>|\\p{Cntrl}].*"))return false;
            String base=part.split("\\.",2)[0].trim().toUpperCase(Locale.ROOT);
            if(base.matches("(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|(COM|LPT)[0-9\\u00b9\\u00b2\\u00b3])"))return false;
        }
        return true;
    }
    final class Session implements AutoCloseable{
        final SFTPClient sftp;final SSHClient ssh;final long expires,ticket;private long downloaded;
        Session(SFTPClient sftp,SSHClient ssh,long expires,long ticket){this.sftp=sftp;this.ssh=ssh;this.expires=expires;this.ticket=ticket;}
        private void check(String path)throws IOException{
            if(!RuveSftp.validPath(path)||closed||active!=ssh||SystemClock.elapsedRealtime()>=expires)
                throw new IOException("SFTP path or session unavailable");
        }
        synchronized List<RemoteResourceInfo> list(String directory)throws IOException{
            check(directory);final int[] count={0};
            return sftp.ls(directory,(RemoteResourceSelector)entry->{
                if(++count[0]>256)return RemoteResourceSelector.Result.BREAK;
                String name=entry.getName();
                return !name.contains("/")&&validPath("/"+name)&&SftpListingPolicy.visibleKind(directory,entry.isDirectory(),entry.isRegularFile())?
                    RemoteResourceSelector.Result.ACCEPT:RemoteResourceSelector.Result.CONTINUE;
            });
        }
        synchronized long read(String path,OutputStream output)throws IOException{
            check(path);if("/".equals(path))throw new IOException("File path required");
            try(RemoteFile file=sftp.open(path,EnumSet.of(OpenMode.READ))){
                byte[] data=new byte[16384];long offset=0;
                while(true){
                    check(path);
                    if(offset>MAX_BYTES)throw new IOException("SFTP file exceeds 64 MiB");
                    int n=file.read(offset,data,0,(int)Math.min(data.length,MAX_BYTES-offset+1));
                    if(n<0)return offset;
                    if(n==0||offset+n>MAX_BYTES)throw new IOException("SFTP file size unavailable");
                    check(path);if(downloaded+n>72L*1024*1024)throw new IOException("SFTP session quota exceeded");
                    downloaded+=n;output.write(data,0,n);offset+=n;
                }
            }
        }
        @Override public void close(){expire(ticket,ssh);}
    }
}


