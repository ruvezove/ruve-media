package dev.ruve.media;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import org.json.*;
import java.io.*;
import java.util.concurrent.*;

final class SftpBrowser {
    static final int SAVE=8731;
    private final Activity host;
    private final Runnable changed;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private String route="", profile="", request, path="/", status="";
    private Connection peer;
    private boolean shown, online, busy, probing;
    private Boolean grant;
    private String gateStatus="";
    private volatile int epoch;
    private volatile RuveSftp transport;
    private volatile RuveSftp.Session session;
    private JSONArray rows=new JSONArray();
    private File staged;
    SftpBrowser(Activity host,Runnable changed){this.host=host;this.changed=changed;}

    void configure(Connection c,String stamp,String profile,boolean active){
        if(!route.equals(stamp)||peer!=c){reset(false);route=stamp;peer=c;this.profile=profile;}
        if(online&&!active)reset(true);
        online=active&&c!=null&&c.bluetooth==null&&!PairCode.LOOPBACK.equals(c.host);
        if(shown&&online&&grant==null&&!probing)probe();
    }
    private void probe(){
        if(!shown||!online||probing)return;
        final int valid=epoch;final Connection c=peer;final String id=profile;
        probing=true;grant=null;gateStatus="Проверяю доступность SFTP на ПК…";
        io.execute(()->{
            Boolean supported=null;
            try(RuveSftp client=new RuveSftp(host,id,c)){if(valid==epoch)supported=client.enabled();}
            catch(Exception ignored){}
            final Boolean result=supported;
            host.runOnUiThread(()->{
                if(valid!=epoch||!shown||!online)return;
                probing=false;grant=Boolean.TRUE.equals(result);
                gateStatus=result==null?"Не удалось проверить SFTP.":grant?"":"SFTP отключён или не поддерживается на ПК.";
                changed.run();
            });
        });
    }
    private synchronized void reset(boolean preserveSave){
        epoch++;busy=false;probing=false;grant=null;gateStatus="";request=null;path="/";rows=new JSONArray();status="";
        var old=transport;transport=null;session=null;
        if(old!=null)Executors.defaultThreadFactory().newThread(old::close).start();
        if(!preserveSave&&staged!=null){staged.delete();staged=null;}
    }
    void forgetIdentity(String id,Connection pair){
        reset(false);
        io.execute(()->{try(RuveSftp own=new RuveSftp(host,id,pair)){own.forgetLocalIdentity();}catch(Exception ignored){}});
    }
    void hide(){shown=false;reset(false);}
    void pause(){online=false;reset(true);}
    void destroy(){hide();io.shutdownNow();}
    void state(JSONObject out)throws JSONException{
        out.put("sftpAvailable",online&&Boolean.TRUE.equals(grant)).put("sftpCanCheck",online&&!probing&&!busy).put("sftpGateStatus",gateStatus).put("sftpBusy",busy).put("sftpPending",request!=null)
           .put("sftpConnected",session!=null).put("sftpPath",path).put("sftpRows",rows).put("sftpStatus",status);
    }
    void act(String op,String value){
        if("sftp-open".equals(op)){if(!shown){shown=true;if(online)probe();}return;}
        if("sftp-close".equals(op)){hide();return;}
        if(!value.startsWith(route+"|"))return;
        value=value.substring(route.length()+1);
        if("sftp-disconnect".equals(op)){reset(false);changed.run();return;}
        if("sftp-refresh".equals(op)){if(shown&&online&&!busy&&session==null)probe();return;}
        if(!shown||!online||busy||!Boolean.TRUE.equals(grant))return;
        if("sftp-revoke".equals(op)){
            final Connection c=peer;final String id=profile;
            reset(false);final int valid=epoch;busy=true;status="Отзываю доступ…";changed.run();
            io.execute(()->{try(RuveSftp own=new RuveSftp(host,id,c)){
                if(valid!=epoch)return;
                boolean revoked=own.revoke();
                finish(valid,()->status=revoked?"Доступ отозван.":"ПК не подтвердил отзыв.");
            }catch(Exception e){finish(valid,()->status="Не удалось отозвать доступ на ПК.");}});
            return;
        }
        if(!"sftp-request".equals(op)&&!"sftp-connect".equals(op)&&!"sftp-list".equals(op)&&!"sftp-download".equals(op))return;
        final int valid=epoch;final Connection c=peer;final String profileId=profile, approval=request;
        final String directory=path, target=value;
        if("sftp-connect".equals(op)&&approval==null)return;
        if("sftp-download".equals(op)&&!listed(value,false))return;
        if("sftp-list".equals(op)&&!parent(directory).equals(value)&&!listed(value,true))return;
        busy=true;status="Подключение…";changed.run();
        io.execute(()->{
            File file=null;
            try{
                if(valid!=epoch)return;
                if("sftp-request".equals(op)){
                    RuveSftp current;
                    synchronized(this){
                        if(valid!=epoch)return;
                        if(transport==null)transport=new RuveSftp(host,profileId,c);
                        current=transport;
                    }
                    String id=current.request();
                    finish(valid,()->{request=id;status="Подтверди запрос на ПК, затем нажми «Подключиться».";});
                }else if("sftp-connect".equals(op)){
                    var current=transport;if(current==null)throw new IOException();
                    var opened=current.connect(approval);
                    if(opened==null){finish(valid,()->status="ПК ещё не подтвердил запрос.");return;}
                    synchronized(this){if(valid!=epoch){opened.close();return;}session=opened;}load(valid,opened,"/");
                }else {
                    var opened=session;if(opened==null)throw new IOException();
                    if("sftp-list".equals(op))load(valid,opened,target);
                    else {
                        file=File.createTempFile("ruve-sftp-", ".tmp",host.getCacheDir());
                        try(OutputStream output=new FileOutputStream(file)){opened.read(target,output);}
                        File ready=file;
                        host.runOnUiThread(()->{
                            if(valid!=epoch||!shown){ready.delete();return;}
                            busy=false;if(staged!=null)staged.delete();staged=ready;status="Выбери место сохранения.";
                            try{host.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                                .putExtra(Intent.EXTRA_TITLE,target.substring(target.lastIndexOf('/')+1)),SAVE);}
                            catch(RuntimeException ex){staged.delete();staged=null;status="Не удалось открыть системное окно.";}
                            changed.run();
                        });
                    }
                }
            }catch(Exception failure){if(file!=null)file.delete();finish(valid,()->{
                if(session!=null){reset(false);}
                status="Действие SFTP не выполнено. Проверь разрешение и соединение с ПК.";
            });}
        });
    }
    private static String parent(String p){int i=p.lastIndexOf('/');return i<=0?"/":p.substring(0,i);}
    private boolean listed(String candidate,boolean dir){
        for(int i=0;i<rows.length();i++){JSONObject r=rows.optJSONObject(i);if(r!=null&&r.optBoolean("dir")==dir&&candidate.equals(r.optString("path")))return true;}
        return false;
    }
    private void load(int valid,RuveSftp.Session opened,String target)throws Exception{
        JSONArray next=new JSONArray();
        for(var item:opened.list(target)){
            String name=item.getName(), child=("/".equals(target)?"":target)+"/"+name;
            if(RuveSftp.validPath(child))next.put(new JSONObject().put("name",name).put("path",child).put("dir",item.isDirectory()));
        }
        finish(valid,()->{path=target;rows=next;request=null;status="Подключено · только чтение";});
    }
    private void finish(int valid,Runnable work){
        host.runOnUiThread(()->{if(valid==epoch&&shown){busy=false;work.run();changed.run();}});
    }
    boolean result(int code,int result,Intent data){
        if(code!=SAVE)return false;
        File file=staged;staged=null;
        if(file==null)return true;
        Uri uri=data==null?null:data.getData();
        if(result!=Activity.RESULT_OK||uri==null){file.delete();return true;}
        int valid=epoch;io.execute(()->{
            boolean ok=false;
            try(InputStream in=new FileInputStream(file);OutputStream out=host.getContentResolver().openOutputStream(uri)){
                if(out!=null&&valid==epoch){byte[] bytes=new byte[16384];int n;while(valid==epoch&&(n=in.read(bytes))!=-1)out.write(bytes,0,n);ok=valid==epoch;}
            }catch(Exception ignored){}finally{file.delete();}
            boolean success=ok;finish(valid,()->status=success?"Файл сохранён.":"Не удалось сохранить файл.");
        });return true;
    }
}

