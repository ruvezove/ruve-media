package dev.ruve.media;

import android.os.SystemClock;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.net.ssl.*;

final class Connection {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final java.util.concurrent.locks.ReentrantLock BLUETOOTH_WIRE=new java.util.concurrent.locks.ReentrantLock();
    final String host,pin,token,bluetooth;
    final int port;
    private final SSLSocketFactory tls;
    private static final class ClockAnchor {
        final long epoch,elapsed;
        ClockAnchor(long epoch,long elapsed){this.epoch=epoch;this.elapsed=elapsed;}
    }
    private volatile ClockAnchor clock;

    Connection(String host,int port,String pin,String token) throws Exception {
        this(host,port,pin,token,null);
    }
    Connection(String host,int port,String pin,String token,String bluetooth) throws Exception {
        if(!(bluetooth==null?PairCode.allowedAddress(host):PairCode.LOOPBACK.equals(host)&&BluetoothLink.validAddress(bluetooth))||port!=PairCode.PORT||!PairCode.PIN.matcher(pin).matches()||
           token!=null&&!TOKEN.matcher(token).matches())throw new IOException("Неверный адрес или код.");
        this.host=host;this.port=port;this.bluetooth=bluetooth;this.pin=pin.toUpperCase(Locale.ROOT);this.token=token;
        tls=tlsFor(this.host,this.pin);
    }
    static SSLSocketFactory tlsFor(String host,String pin) throws GeneralSecurityException {
        final byte[] expected=decodePin(pin);
        X509TrustManager trust=new X509TrustManager(){
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] chain,String auth) throws CertificateException {
                throw new CertificateException("Mutual client certificates are not used.");
            }
            public void checkServerTrusted(X509Certificate[] chain,String auth) throws CertificateException {
                if(chain==null||chain.length<1)throw new CertificateException("RM-TLS-NO-CERT");
                try{
                    byte[] got=MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if(!MessageDigest.isEqual(expected,got))throw new PinMismatch();
                }catch(NoSuchAlgorithmException e){throw new CertificateException(e);}
                chain[0].checkValidity();
                if(!hasExactIp(chain[0],host))throw new CertificateException("RM-TLS-IP-SAN");
            }
        };
        SSLContext context=SSLContext.getInstance("TLS");
        context.init(null,new TrustManager[]{trust},RANDOM);
        return context.getSocketFactory();
    }
    private static boolean hasExactIp(X509Certificate leaf,String host) throws CertificateParsingException {
        java.util.Collection<java.util.List<?>> names=leaf.getSubjectAlternativeNames();
        if(names==null)return false;
        for(java.util.List<?> name:names)
            if(name.size()>=2&&Integer.valueOf(7).equals(name.get(0))&&host.equals(name.get(1)))return true;
        return false;
    }
    private static byte[] decodePin(String s){
        byte[] data=new byte[32];for(int i=0;i<32;i++)data[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16);return data;
    }
    static Connection fromSaved(JSONObject o) throws Exception {
        return new Connection(o.getString("host"),o.getInt("port"),o.getString("pin"),o.getString("token"),o.optString("bluetooth",null));
    }
    JSONObject saved() throws Exception {
        return new JSONObject().put("host",host).put("port",port).put("pin",pin).put("token",token).put("bluetooth",bluetooth);
    }
    static Connection pair(PairCode code,String label,String bluetooth,Runnable connected) throws Exception {
        Connection draft=new Connection(code.host,code.port,code.pin,null,bluetooth);
        draft.syncClock();
        if(PairCode.expired(code.expires,draft.serverNow()))
            throw new IOException("Код истёк. Нажми «Показать QR» на ПК ещё раз и сканируй новый.");
        connected.run();
        JSONObject reply=draft.json("/pair",new JSONObject().put("code",code.secret).put("label",label),true);
        Connection result=new Connection(draft.host,draft.port,draft.pin,reply.getString("token"),bluetooth);
        result.clock=draft.clock;
        return result;
    }
    private void syncClock()throws Exception{
        JSONObject p=json("/probe",null,false);
        long time=p.optLong("time",0);
        if(p.optInt("protocol",-1)!=2)throw new IOException("На ПК нужна новая версия Ruve Media. Заверши старую версию через трей.");
        if(time<1_500_000_000L||time>5_000_000_000L)throw new IOException("ПК сообщил неверную дату. Включи автоматическое время на ПК.");
        clock=new ClockAnchor(time,SystemClock.elapsedRealtime());
    }
    private long serverNow(){ClockAnchor ref=clock;return ref==null?0:ref.epoch+(SystemClock.elapsedRealtime()-ref.elapsed)/1000;}
    private static byte[] bounded(InputStream in,int limit)throws IOException{
        if(in==null)return new byte[0];
        try(InputStream src=in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];int n,total=0;
            while((n=src.read(buf))!=-1){total+=n;if(total>limit)throw new IOException("Слишком большой ответ.");out.write(buf,0,n);}
            return out.toByteArray();
        }
    }
    private byte[] request(String path,JSONObject body,boolean pairing,int limit) throws Exception {
        if(bluetooth==null)return requestOver(path,body,pairing,limit,port);
        BLUETOOTH_WIRE.lockInterruptibly();
        try(BluetoothLink link=BluetoothLink.open(bluetooth)){
            return requestOver(path,body,pairing,limit,link.port());
        }finally{BLUETOOTH_WIRE.unlock();}
    }
    String routeName(){return bluetooth!=null?"Bluetooth":PairCode.isTailnet(host)?"Tailscale · "+host:host;}
    private byte[] requestOver(String path,JSONObject body,boolean pairing,int limit,int localPort) throws Exception{
        return requestOver(path,body,pairing,limit,localPort,null);
    }
    private byte[] requestOver(String path,JSONObject body,boolean pairing,int limit,int localPort,WallpaperReply wallpaper) throws Exception{
        return requestOver(path,body,pairing,limit,localPort,wallpaper,()->true);
    }
    private byte[] requestOver(String path,JSONObject body,boolean pairing,int limit,int localPort,WallpaperReply wallpaper,java.util.function.BooleanSupplier allowWrite) throws Exception{
        boolean probe="/probe".equals(path);
        HttpsURLConnection c=(HttpsURLConnection)new URI("https",null,host,localPort,path,null,null).toURL().openConnection(Proxy.NO_PROXY);
        c.setSSLSocketFactory(tls);
        c.setConnectTimeout(wallpaper==null?3800:2000);c.setReadTimeout(pairing?62_000:wallpaper==null?4500:2500);
        c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setRequestProperty("Accept",wallpaper!=null||path.startsWith("/artwork/")?"image/jpeg":"application/json");
        if(wallpaper!=null&&WallImage.tag(wallpaper.cached))c.setRequestProperty("If-None-Match",wallpaper.cached);
        if(!pairing&&!probe){
            authorize(c);
        }
        try{
            if(body!=null){
                byte[] data=body.toString().getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");c.setDoOutput(true);c.setFixedLengthStreamingMode(data.length);
                c.setRequestProperty("Content-Type","application/json; charset=utf-8");
                if(!allowWrite.getAsBoolean())throw new IOException("No active session");
                  try(OutputStream out=c.getOutputStream()){if(!allowWrite.getAsBoolean())throw new IOException("No active session");out.write(data);}
            }
            int status=c.getResponseCode();
            if(wallpaper!=null){
                wallpaper.status=status;
                wallpaper.tag=c.getHeaderField("ETag");
                if(status==304||status==404||status==204)return null;
                if(status==200&&!"image/jpeg".equalsIgnoreCase(c.getContentType()))throw new IOException("Формат обоев не поддерживается.");
            }
            if(status!=200){
                String reason="";
                if(pairing)try{reason=new JSONObject(new String(bounded(c.getErrorStream(),1024),StandardCharsets.UTF_8)).optString("reason");}
                               catch(Exception ignored){}
                throw new Response(status,pairing,probe,reason);
            }
            int len=c.getContentLength();
            if(len>limit)throw new IOException("Слишком большой ответ.");
            return bounded(c.getInputStream(),limit);
        }finally{c.disconnect();}
    }
    JSONObject yasbStatus()throws Exception{
        ensureClock();return json("/integration/yasb",null,false);
    }
    JSONObject setYasbPower(boolean enabled,String revision)throws Exception{
        if(!YasbWire.revision(revision))throw new IOException("Invalid YASB revision.");
        ensureClock();
        return json("/integration/yasb",new JSONObject().put("powerCarouselEnabled",enabled).put("revision",revision),false);
    }
    private void authorize(HttpsURLConnection c)throws IOException{
            if(token==null)throw new IOException("Нет сопряжения.");
            byte[] n=new byte[16];RANDOM.nextBytes(n);
            StringBuilder hex=new StringBuilder(32);
            for(byte x:n){int z=x&255;hex.append("0123456789abcdef".charAt(z>>>4)).append("0123456789abcdef".charAt(z&15));}
            c.setRequestProperty("Authorization","Bearer "+token);
            c.setRequestProperty("X-Ruve-Nonce",hex.toString());
            c.setRequestProperty("X-Ruve-Time",Long.toString(serverNow()));
    }
    private JSONObject exchange(String path,JSONObject body)throws Exception{
        ensureClock();
        byte[] bytes=request(path,body,false,TransferWire.MAX_TEXT*6+1024);
        return bytes.length==0?new JSONObject():new JSONObject(TransferWire.decode(bytes));
    }
    JSONObject readClipboardOffer()throws Exception{return exchange("/clipboard",null);}
    void offerClipboard(String text)throws Exception{
        if(!TransferWire.text(text))throw new IOException("???????????? ?????.");
        exchange("/clipboard",new JSONObject().put("text",text));
    }
    JSONObject exchangeFiles()throws Exception{return exchange("/files",null);}
    JSONObject offerFile(String name,long size,String sha)throws Exception{
        if(!TransferWire.name(name)||size<0||size>(bluetooth==null?TransferWire.MAX_FILE:TransferWire.BT_FILE)||!TransferWire.sha(sha))
            throw new IOException("???????????? ????.");
        return exchange("/files/offer",new JSONObject().put("name",name).put("size",size).put("sha256",sha));
    }
    void cancelFile(String id)throws Exception{
        if(!TransferWire.id(id))return;
        exchange("/files/cancel/"+id,new JSONObject());
    }
    interface FileProgress {
        boolean active();
        void update(long bytes);
        void bind(Runnable cancel);
    }
    void uploadFile(String id,File staged,TransferWire.Offer offer,FileProgress progress)throws Exception{
        if(!TransferWire.id(id)||staged.length()!=offer.size())throw new IOException("???? ?????????.");
        transferFile(true,id,staged,offer,progress);
    }
    void downloadFile(File temp,TransferWire.Offer offer,FileProgress progress)throws Exception{
        if(!TransferWire.id(offer.id()))throw new IOException("???????????? ???????????.");
        transferFile(false,offer.id(),temp,offer,progress);
    }
    private void transferFile(boolean upload,String id,File local,TransferWire.Offer offer,FileProgress progress)throws Exception{
        long cap=bluetooth==null?TransferWire.MAX_FILE:TransferWire.BT_FILE;
        long size=offer.size();
        if(size<0||size>cap||!TransferWire.sha(offer.sha256())||!progress.active())throw new InterruptedIOException("???????? ????????.");
        ensureClock();
        if(bluetooth==null)transferFileOn(upload,id,local,offer,progress,port);
        else {
            if(!BLUETOOTH_WIRE.tryLock(1800,java.util.concurrent.TimeUnit.MILLISECONDS))throw new IOException("Bluetooth ?????.");
            try(BluetoothLink link=BluetoothLink.open(bluetooth)){
                transferFileOn(upload,id,local,offer,progress,link.port());
            }finally{BLUETOOTH_WIRE.unlock();}
        }
    }
    private void transferFileOn(boolean upload,String id,File local,TransferWire.Offer offer,FileProgress progress,int localPort)throws Exception{
        if(!progress.active())throw new InterruptedIOException("???????? ????????.");
        var uri=new URI("https",null,host,localPort,"/files/"+(upload?"upload/":"download/")+id,null,null);
        HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection(Proxy.NO_PROXY);
        c.setSSLSocketFactory(tls);c.setConnectTimeout(3800);c.setReadTimeout(8000);
        c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setRequestProperty("Accept",upload?"application/json":"application/octet-stream");
        c.setRequestProperty("Accept-Encoding","identity");
        authorize(c);
        long deadline=SystemClock.elapsedRealtime()+60_000;
        progress.bind(c::disconnect);
        try{
            if(upload){
                c.setRequestMethod("POST");c.setDoOutput(true);c.setFixedLengthStreamingMode(offer.size());
                c.setRequestProperty("Content-Type","application/octet-stream");
                try(InputStream input=new FileInputStream(local);OutputStream output=c.getOutputStream()){
                    pipeFile(input,output,offer,progress,deadline);
                }
                int response=c.getResponseCode();
                if(response!=200&&response!=204)throw new Response(response,false,false,"");
                if(response==200)bounded(c.getInputStream(),2048);
            }else{
                int response=c.getResponseCode();
                if(response!=200)throw new Response(response,false,false,"");
                String type=c.getContentType();
                if(c.getContentLengthLong()!=offer.size()||type==null||!"application/octet-stream".equalsIgnoreCase(type)
                   ||c.getHeaderField("Content-Encoding")!=null)throw new IOException("????? ?? ?? ????????? ? ???????????? ??????.");
                try(InputStream input=c.getInputStream();OutputStream output=new FileOutputStream(local)){
                    pipeFile(input,output,offer,progress,deadline);
                }
            }
        }finally{progress.bind(null);c.disconnect();}
    }
    private static void pipeFile(InputStream input,OutputStream output,TransferWire.Offer offer,FileProgress progress,long deadline)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] buf=new byte[32*1024];long total=0;
        for(int n;(n=input.read(buf))!=-1;){
            if(!progress.active()||SystemClock.elapsedRealtime()>deadline)throw new InterruptedIOException("???????? ???????? ??? ???????.");
            if(n==0)continue;
            total+=n;if(total>offer.size())throw new IOException("????? ?? ?????? ????????????? ?????.");
            digest.update(buf,0,n);output.write(buf,0,n);progress.update(total);
        }
        if(total!=offer.size()||!MessageDigest.isEqual(TransferWire.digest(offer.sha256()),digest.digest()))
            throw new IOException("??????????? ????? ????? ?? ???????.");
        if(!progress.active()||SystemClock.elapsedRealtime()>deadline)throw new InterruptedIOException("???????? ???????? ??? ???????.");
    }
    JSONObject findPhoneReport(JSONObject report,java.util.function.BooleanSupplier allowWrite)throws Exception{
        if(token==null||!allowWrite.getAsBoolean())throw new IOException("No active session");
        ensureClock();
        if(!allowWrite.getAsBoolean())throw new IOException("No active session");
        final byte[] reply;
        if(bluetooth==null){
            reply=requestOver("/find-phone/report",report,false,16_384,port,null,allowWrite);
        }else{
            BLUETOOTH_WIRE.lockInterruptibly();
            try{
                if(!allowWrite.getAsBoolean())throw new IOException("No active session");
                try(BluetoothLink link=BluetoothLink.open(bluetooth)){
                    reply=requestOver("/find-phone/report",report,false,16_384,link.port(),null,allowWrite);
                }
            }finally{BLUETOOTH_WIRE.unlock();}
        }
        return new JSONObject(new String(reply,StandardCharsets.UTF_8));
    }
    JSONObject monitor()throws Exception{ensureClock();return json("/monitor",null,false);}
    JSONObject sftpGet()throws Exception{
        if(bluetooth!=null)throw new IOException("SFTP is not supported over Bluetooth");
        ensureClock();return json("/sftp",null,false);
    }
    JSONObject sftpPost(String action,JSONObject body)throws Exception{
        if(bluetooth!=null||!("request".equals(action)||"lease".equals(action)||"revoke".equals(action)))
            throw new IOException("SFTP request unavailable");
        ensureClock();return json("/sftp/"+action,body,false);
    }
    long sftpServerNowMs(){return serverNow()*1000L;}

    JSONObject phoneNoticeReport(JSONObject body,java.util.function.BooleanSupplier allowWrite)throws Exception{
        if(bluetooth!=null||token==null||!allowWrite.getAsBoolean())throw new IOException("Notifications unavailable");
        ensureClock();
        return new JSONObject(new String(requestOver("/phone-notices/report",body,false,4096,port,null,allowWrite),StandardCharsets.UTF_8));
    }
    JSONObject contacts(String action,JSONObject body,java.util.function.BooleanSupplier allowWrite)throws Exception{
        if(bluetooth!=null||token==null||!(action.equals("open")||action.equals("poll")||action.equals("answer")||action.equals("sync")||action.equals("close")))
            throw new IOException("Contacts unavailable");
        if(!allowWrite.getAsBoolean())throw new IOException("No active session");
        ensureClock();
        return new JSONObject(new String(requestOver("/contacts/"+action,body,false,4096,port,null,allowWrite),StandardCharsets.UTF_8));
    }
    private JSONObject json(String path,JSONObject p,boolean pairing) throws Exception {
        return new JSONObject(new String(request(path,p,pairing,16_384),StandardCharsets.UTF_8));
    }
    private void ensureClock()throws Exception{
        ClockAnchor ref=clock;if(ref==null||SystemClock.elapsedRealtime()-ref.elapsed>600_000)syncClock();
    }
    JSONObject state()throws Exception{
        ensureClock();
        try{return json("/state",null,false);}
        catch(Response ex){if(ex.status!=401)throw ex;syncClock();return json("/state",null,false);}
    }
    JSONObject phoneState(JSONObject media,boolean sharing)throws Exception{
        ensureClock();
        return json("/phone",new JSONObject().put("state",media==null?JSONObject.NULL:media).put("sharing",sharing),false);
    }
    JSONObject phoneState(PhoneMediaShare.Snapshot snapshot)throws Exception{
        ensureClock();
        return json("/phone",snapshot.body(),false);
    }
    boolean samePeer(Connection other){
        return other!=null&&port==other.port&&host.equals(other.host)&&pin.equals(other.pin)&&
            java.util.Objects.equals(token,other.token)&&java.util.Objects.equals(bluetooth,other.bluetooth);
    }
    void action(String name,Integer value,String track)throws Exception {
        action(name,value,track,null);
    }
    void action(String name,Integer value,String track,String sourceId)throws Exception{
        ensureClock();
        JSONObject body=new JSONObject().put("action",name);
        if(track!=null)body.put("track",track);
        if(sourceId!=null){
            if(!PhoneMediaShare.isSourceId(sourceId))throw new IOException("Invalid media source.");
            body.put("sourceId",sourceId);
        }
        if(value!=null)body.put("value",value);
        json("/action",body,false);
    }
    void selectSource(String sourceId)throws Exception{
        if(sourceId!=null&&!PhoneMediaShare.isSourceId(sourceId))throw new IOException("Invalid media source.");
        ensureClock();
        json("/action",new JSONObject().put("action","source").put("sourceId",sourceId==null?JSONObject.NULL:sourceId),false);
    }
    JSONObject presentationStatus()throws Exception{
        ensureClock();
        return json("/presentation",null,false);
    }
    void presentationAction(String action,String token)throws Exception{
        if(!PresentationWire.action(action)||!PresentationWire.token(token))throw new IOException("Недопустимое действие показа.");
        ensureClock();
        JSONObject reply=json("/presentation",new JSONObject().put("action",action).put("token",token),false);
        if(!reply.optBoolean("ok",false))throw new IOException("ПК не подтвердил переключение.");
    }
    byte[] art(String id)throws Exception{
        if(!PairCode.PIN.matcher(id).matches())throw new IOException("Некорректная обложка.");
        byte[] jpeg=request("/artwork/"+id,null,false,250_000);
        if(!MessageDigest.isEqual(decodePin(id),MessageDigest.getInstance("SHA-256").digest(jpeg)))
            throw new IOException("Обложка изменилась.");
        return jpeg;
    }
    static final class WallpaperReply{
        final String cached;
        String tag;
        byte[] bytes;
        int status;
        WallpaperReply(String cached){this.cached=cached;}
    }
    WallpaperReply wallpaper(String cached)throws Exception{
        ensureClock();
        WallpaperReply reply=new WallpaperReply(cached);
        if(bluetooth==null)reply.bytes=requestOver("/wallpaper",null,false,WallImage.WIRE_LIMIT,port,reply);
        else {
            // Optional traffic cannot jump ahead of queued media work.
            if(!BLUETOOTH_WIRE.tryLock(100,java.util.concurrent.TimeUnit.MILLISECONDS))return null;
            try(BluetoothLink link=BluetoothLink.open(bluetooth)){
                reply.bytes=requestOver("/wallpaper",null,false,WallImage.WIRE_LIMIT,link.port(),reply);
            }finally{BLUETOOTH_WIRE.unlock();}
        }
        if(reply.status==304&&(!WallImage.tag(cached)||!cached.equalsIgnoreCase(reply.tag)))throw new IOException("Некорректный ответ обоев.");
        if(reply.status==200&&!WallImage.matches(reply.tag,reply.bytes))throw new IOException("Обои изменились.");
        return reply;
    }
    static final class PinMismatch extends CertificateException { private static final long serialVersionUID=1; PinMismatch(){super("RM-TLS-PIN");} }
    static final class Response extends IOException{
        private static final long serialVersionUID=1L;
        final int status;
        Response(int s,boolean pairing,boolean probe,String reason){super(message(s,pairing,probe,reason));status=s;}
        private static String message(int s,boolean pairing,boolean probe,String reason){
            if(probe&&s==404)return "На ПК запущена старая версия. Выйди из неё через трей и открой Ruve Media 0.1.7.";
            if(probe&&s==403)return "ПК ответил, но адрес телефона не входит в сеть выбранного интерфейса.";
            if(pairing){
                if("declined".equals(reason))return "Запрос отклонён в окне на ПК. Создай новый QR.";
                if(s==408)return "ПК не подтвердил запрос вовремя. Создай новый QR и ответь в окне Windows.";
                if(s==410)return "Код истёк. Создай и отсканируй новый QR.";
                if(s==403||s==409)return "Код уже использован или закрыт. Создай новый QR; при старой паре нажми «Отозвать пару» на ПК.";
            }
            if(s==401)return "Пара ПК больше не действительна. Отзови старую пару на ПК и создай новую.";
            if(s==409)return "Это действие сейчас недоступно в плеере.";
            if(s==429)return "Дай ПК секунду и повтори.";
            return "Ответ ПК: "+s;
        }
    }
}
