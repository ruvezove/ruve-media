package dev.ruve.media;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import java.io.*;
import java.security.MessageDigest;
import java.util.concurrent.*;
import org.json.JSONObject;
import org.json.JSONException;

/** Visible, pair-scoped text and document exchanges. No observer on the Android clipboard. */
final class PeerTransfer {
    static final int PICK=61,SAVE=62;
    private static final String CLIP="clipboard",FILES="files";
    private final Activity activity;
    private final Runnable changed;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final ExecutorService interrupt=Executors.newSingleThreadExecutor();
    private final Runnable tick=()->{scheduled=false;poll();};
    private volatile Connection peer;
    private volatile long generation;
    private volatile boolean usable,destroyed;
    private String route="",module="",draft="",clipText="",clipStatus="",fileStatus="";
    private boolean clipAllowed,fileAllowed,clipBusy,fileBusy,polling,scheduled;
    private long clipGeneration;
    private long cap,draftSeq=-1;
    private int progress=-1;
    private TransferWire.Offer incoming,outgoing;
    private File staged,received;
    private String offeredId="";
    private Picker picker;
    private volatile Runnable abort;
    private final File cache;
    private record Picker(int request,long gen,Connection peer,TransferWire.Offer offer,File stage){}
    private record Snapshot(TransferWire.Offer incoming,TransferWire.Offer outgoing){}
    PeerTransfer(Activity a,Runnable changed){
        activity=a;this.changed=changed;cache=new File(activity.getCacheDir(),"ruve-exchange");
        File[] stale=cache.listFiles((dir,name)->name.matches("ruve-transfer-[0-9]+\\.part"));
        if(stale!=null)for(File f:stale)if(f.isFile())f.delete();
    }
    void mode(String what,boolean open){
        if(open){
            if(!module.equals(what)){reset(true);module=what;schedule(0);}
        }else if(module.equals(what)){reset(true);module="";}
    }
    void configure(Connection c,String stamp,boolean foreground,JSONObject reported){
        boolean valid=c!=null&&c.token!=null;
        boolean clip=valid&&reported!=null&&reported.optBoolean("clipboardEnabled");
        boolean files=valid&&reported!=null&&reported.optBoolean("filesEnabled");
        long ncap=files?TransferWire.cap(reported.optLong("fileMaxBytes",0),c.bluetooth!=null):0;
        if(!route.equals(stamp)||peer!=c){reset(true);route=stamp;peer=c;}
        if((clipAllowed&&!clip)||(fileAllowed&&(!files||ncap==0)))reset(true);
        if(usable&&(!valid||!foreground)&&picker==null)reset(true);
        clipAllowed=clip;fileAllowed=files&&ncap>0;cap=ncap;usable=valid&&foreground;
        if(usable&&fileAllowed&&FILES.equals(module)&&!polling&&!fileBusy&&picker==null&&!scheduled)schedule(50);
    }
    void pause(){
        usable=false;
        if(picker==null)reset(true);
        else {main.removeCallbacks(tick);scheduled=false;} // Document picker is a user action; accept its result only for the same route.
    }
    void close(){
        destroyed=true;reset(false);io.shutdownNow();interrupt.shutdown();
    }
    private void reset(boolean cancelOnPeer){
        Connection old=peer;String id=offeredId;
        generation++;clipGeneration++;scheduled=false;clipBusy=false;fileBusy=false;polling=false;progress=-1;picker=null;
        offeredId="";incoming=null;outgoing=null;draft="";draftSeq++;clipText="";clipStatus="";fileStatus="";
        File saved=staged,got=received;staged=null;received=null;
        main.removeCallbacks(tick);stopTransport();
        if(saved!=null)saved.delete();if(got!=null)got.delete();
        if(cancelOnPeer&&old!=null&&TransferWire.id(id)&&!destroyed){
            // A cancellation refers only to the already-issued offer on its original authenticated peer.
            try{interrupt.execute(()->{try{old.cancelFile(id);}catch(Exception ignored){}});}catch(RejectedExecutionException ignored){}
        }
    }
    private void stopTransport(){
        Runnable disconnect=abort;abort=null;
        if(disconnect!=null)try{interrupt.execute(disconnect);}catch(RejectedExecutionException ignored){}
    }
    private boolean alive(Connection c,long ticket){return !destroyed&&usable&&peer==c&&generation==ticket;}
    private void post(Connection c,long ticket,Runnable run){
        main.post(()->{if(!destroyed&&peer==c&&generation==ticket){run.run();changed.run();}});
    }
    private void schedule(long delay){main.removeCallbacks(tick);scheduled=usable&&fileAllowed&&FILES.equals(module);if(scheduled)main.postDelayed(tick,delay);}
    void command(String action,String value){
        switch(action){
            case "clipboard-open"->mode(CLIP,true);
            case "clipboard-close"->mode(CLIP,false);
            case "files-open"->mode(FILES,true);
            case "files-close"->mode(FILES,false);
            case "clipboard-read-local"->localClipboard();
            case "clipboard-send"->clipboard(false,value);
            case "clipboard-request"->clipboard(true,"");
            case "clipboard-apply"->applyClipboard(value);
            case "clipboard-clear"->{if(CLIP.equals(module)){draft="";clipText="";draftSeq++;clipGeneration++;clipBusy=false;clipStatus="Очищено на телефоне";}}
            case "file-pick"->pick();
            case "file-save"->save(value);
            case "file-cancel"->cancel();
        }
    }
    private boolean allowsClipboard(){return usable&&CLIP.equals(module)&&clipAllowed;}
    private void localClipboard(){
        if(!allowsClipboard()||!activity.hasWindowFocus())return;
        try{
            ClipboardManager cb=activity.getSystemService(ClipboardManager.class);
            ClipData clip=cb==null?null:cb.getPrimaryClip();
            CharSequence value=clip==null||clip.getItemCount()!=1?null:clip.getItemAt(0).getText();
            String t=value==null?"":value.toString();
            if(!TransferWire.text(t)){clipStatus="Нет подходящего текста в буфере";return;}
            draft=t;draftSeq++;clipStatus="Текст вставлен в поле, но не отправлен";
        }catch(RuntimeException ex){clipStatus="Буфер сейчас недоступен";}
    }
    private void applyClipboard(String stamp){
        if(!allowsClipboard()||!activity.hasWindowFocus()||!route.equals(stamp)||!TransferWire.text(clipText))return;
        try{
            ClipboardManager cb=activity.getSystemService(ClipboardManager.class);if(cb==null)return;
            ClipData clip=ClipData.newPlainText("Ruve Media",clipText);
            if(Build.VERSION.SDK_INT>=33){PersistableBundle meta=new PersistableBundle();meta.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);clip.getDescription().setExtras(meta);}
            cb.setPrimaryClip(clip);
            clipText="";clipStatus="Скопировано в буфер телефона";
        }catch(RuntimeException ex){clipStatus="Не удалось записать текст в буфер";}
    }
    private void clipboard(boolean receive,String text){
        if(!allowsClipboard()||clipBusy)return;
        if(!receive&&!TransferWire.text(text)){clipStatus="Доступен обычный текст до 32 КБ";return;}
        Connection c=peer;long ticket=generation;
        long actionId=++clipGeneration;
        clipBusy=true;clipStatus=receive?"Получаю предложение…":"Отправляю предложение…";
        io.execute(()->{
            String parsed="",message;
            try{
                if(!alive(c,ticket))return;
                if(receive){
                    JSONObject reply=c.readClipboardOffer();
                    String raw=reply.optString("text","");
                    if(!TransferWire.id(reply.optString("id"))||!TransferWire.text(raw))throw new IOException("Invalid clipboard offer");
                    parsed=raw;message="Получен текст. Можно скопировать его в буфер телефона.";
                }else{c.offerClipboard(text);message="Предложение передано на ПК";}
            }catch(Connection.Response e){message=e.status==404?"Нет предложенного текста":e.status==409?"ПК не принял новое предложение":"Обмен сейчас недоступен";}
            catch(Exception e){message="Обмен сейчас недоступен";}
            String submitted=parsed,result=message;
            post(c,ticket,()->{if(actionId!=clipGeneration)return;clipBusy=false;clipStatus=result;if(receive)clipText=submitted;});
        });
    }
    private Snapshot state(Connection c,long localCap)throws Exception{
        JSONObject o=c.exchangeFiles();long checked=TransferWire.cap(o.optLong("maxFileBytes",0),c.bluetooth!=null);
        long limit=Math.min(localCap,checked);
        return new Snapshot(TransferWire.Offer.parse(o.optJSONObject("outgoing"),limit,false),
            TransferWire.Offer.parse(o.optJSONObject("incoming"),limit,true));
    }
    private void poll(){
        if(!usable||!fileAllowed||!FILES.equals(module)||polling||fileBusy||picker!=null)return;
        long ticket=generation;Connection c=peer;long max=cap;
        polling=true;
        io.execute(()->{
            Snapshot found=null;
            try{if(alive(c,ticket))found=state(c,max);}catch(Exception ignored){}
            Snapshot result=found;
            post(c,ticket,()->{
                polling=false;
                if(result==null){incoming=null;if(fileStatus.isBlank())fileStatus="Не удалось получить состояние обмена";schedule(4000);return;}
                incoming=result.incoming();
                TransferWire.Offer response=result.outgoing();
                if(!offeredId.isEmpty()){
                    if(response!=null&&offeredId.equals(response.id())&&sameFile(outgoing,response)){
                        if("accepted".equals(response.status())&&staged!=null&&usable)startUpload(c,ticket,response);
                        else if("rejected".equals(response.status())||"completed".equals(response.status()))finishOffer("Получатель закрыл предложение");
                    }else if(outgoing!=null){finishOffer("Предложение больше недоступно");}
                }
                schedule(c.bluetooth==null?1600:3500);
            });
        });
    }
    private static boolean sameFile(TransferWire.Offer old,TransferWire.Offer update){
        return old!=null&&old.name().equals(update.name())&&old.size()==update.size()&&old.sha256().equals(update.sha256());
    }
    private void pick(){
        if(!usable||!FILES.equals(module)||!fileAllowed||fileBusy||picker!=null||!offeredId.isEmpty())return;
        picker=new Picker(PICK,generation,peer,null,null);
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{activity.startActivityForResult(pick,PICK);}
        catch(RuntimeException e){picker=null;fileStatus="Не удалось открыть системный выбор";}
    }
    private File temp()throws IOException{
        if(!cache.isDirectory()&&!cache.mkdir())throw new IOException("Временная папка недоступна.");
        return File.createTempFile("ruve-transfer-",".part",cache);
    }
    private void save(String id){
        Connection c=peer;long ticket=generation;TransferWire.Offer value=incoming;
        if(!usable||!FILES.equals(module)||!fileAllowed||fileBusy||picker!=null||value==null||!value.id().equals(id)||"transferring".equals(value.status()))return;
        fileBusy=true;progress=0;fileStatus="Проверяю и получаю файл…";
        io.execute(()->{
            File tmp=null;
            try{
                tmp=temp();c.downloadFile(tmp,value,progress(c,ticket,value.size()));
                if(!alive(c,ticket))throw new InterruptedIOException();
                File verified=tmp;
                main.post(()->{
                    if(!alive(c,ticket)){verified.delete();return;}
                    received=verified;fileBusy=false;progress=-1;
                    picker=new Picker(SAVE,ticket,c,value,verified);
                    // Only now open the create picker: body was copied privately and SHA-256 verified.
                    Intent target=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,value.name()).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    try{activity.startActivityForResult(target,SAVE);fileStatus="Выбери папку для сохранения";}
                    catch(RuntimeException e){picker=null;received=null;verified.delete();fileStatus="Не удалось открыть выбор папки";}
                    changed.run();
                });
            }catch(Exception e){
                if(tmp!=null)tmp.delete();
                post(c,ticket,()->{fileBusy=false;progress=-1;incoming=null;fileStatus="Файл не получен или не прошёл проверку";schedule(0);});
            }
        });
    }
    boolean result(int request,int result,Intent data){
        if(request!=PICK&&request!=SAVE)return false;
        Picker current=picker;
        if(current==null||request!=current.request())return true;
        picker=null;
        Uri uri=data==null?null:data.getData();
        if(result!=Activity.RESULT_OK||uri==null||!"content".equals(uri.getScheme())||current.gen()!=generation||current.peer()!=peer||!FILES.equals(module)||!fileAllowed){
            if(current.stage()!=null){current.stage().delete();received=null;}
            fileStatus="Выбор отменён";schedule(0);changed.run();return true;
        }
        // onActivityResult may precede onStart; queue the chosen file operation only after the foreground returns.
        main.post(()->{
            if(!alive(current.peer(),current.gen())){if(current.stage()!=null)current.stage().delete();return;}
            if(request==PICK)prepareUpload(current,uri);else commit(current,uri);
        });
        return true;
    }
    private void prepareUpload(Picker context,Uri uri){
        Connection c=context.peer();long ticket=context.gen();long max=cap;
        fileBusy=true;progress=-1;fileStatus="Проверяю выбранный файл…";changed.run();
        io.execute(()->{
            File tmp=null;String id="";
            try{
                String name=selectedName(uri);
                if(!TransferWire.name(name))throw new IOException("Invalid filename");
                if(!alive(c,ticket))throw new InterruptedIOException();
                tmp=temp();MessageDigest digest=MessageDigest.getInstance("SHA-256");long total=0;
                try(InputStream in=activity.getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(tmp)){
                    if(in==null)throw new IOException("Cannot open chosen input");
                    byte[] buffer=new byte[32768];long end=SystemClock.elapsedRealtime()+45_000;
                    for(int n;(n=in.read(buffer))!=-1;){
                        if(!alive(c,ticket)||SystemClock.elapsedRealtime()>end)throw new InterruptedIOException();
                        total+=n;if(total>max)throw new IOException("File exceeds limit");
                        digest.update(buffer,0,n);out.write(buffer,0,n);
                    }
                }
                String sha=TransferWire.hex(digest.digest());long size=total;
                if(!alive(c,ticket))throw new InterruptedIOException();
                JSONObject response=c.offerFile(name,size,sha);id=response.optString("id","");
                if(!TransferWire.id(id)||!"waiting".equals(response.optString("status")))throw new IOException("Invalid file offer");
                File verified=tmp;String acceptedId=id;
                main.post(()->{
                    if(!alive(c,ticket)){verified.delete();cancelForeign(c,acceptedId);return;}
                    staged=verified;offeredId=acceptedId;outgoing=new TransferWire.Offer(acceptedId,name,size,sha,"waiting");
                    fileBusy=false;fileStatus="Жду подтверждения на ПК";schedule(100);changed.run();
                });
            }catch(Exception e){
                if(tmp!=null)tmp.delete();if(TransferWire.id(id))cancelForeign(c,id);
                post(c,ticket,()->{fileBusy=false;progress=-1;fileStatus="Файл не предложен: проверь размер и имя";schedule(0);});
            }
        });
    }
    private String selectedName(Uri uri){
        try(var files=activity.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            return files!=null&&files.moveToFirst()&&!files.isNull(0)?files.getString(0):"";
        }
    }
    private void commit(Picker context,Uri uri){
        Connection c=context.peer();long ticket=context.gen();File source=context.stage();
        if(source==null||!source.isFile())return;
        fileBusy=true;fileStatus="Сохраняю в выбранную папку…";changed.run();
        io.execute(()->{
            String message;
            try{
                if(!alive(c,ticket))throw new InterruptedIOException();
                try(InputStream in=new FileInputStream(source);OutputStream out=activity.getContentResolver().openOutputStream(uri,"w")){
                    if(out==null)throw new IOException("Cannot open the chosen output");
                    byte[] bytes=new byte[32768];
                    for(int n;(n=in.read(bytes))!=-1;){if(!alive(c,ticket))throw new InterruptedIOException();out.write(bytes,0,n);}
                }
                message="Файл сохранён";
            }catch(Exception error){message="Не удалось полностью сохранить файл";}
            finally{source.delete();}
            String result=message;post(c,ticket,()->{received=null;fileBusy=false;progress=-1;fileStatus=result;schedule(0);});
        });
    }
    private void startUpload(Connection c,long ticket,TransferWire.Offer offer){
        File source=staged;
        fileBusy=true;progress=0;fileStatus="Передаю на ПК…";
        io.execute(()->{
            String text;
            try{c.uploadFile(offer.id(),source,offer,progress(c,ticket,offer.size()));text="Файл передан и проверен на ПК";}
            catch(Exception ex){text="Передача отменена или не подтверждена ПК";cancelForeign(c,offer.id());}
            String message=text;
            post(c,ticket,()->{finishOffer(message);schedule(0);});
        });
    }
    private Connection.FileProgress progress(Connection c,long ticket,long size){
        return new Connection.FileProgress(){
            private long last;
            public boolean active(){return alive(c,ticket);}
            public void bind(Runnable disconnect){
                if(disconnect!=null&&!alive(c,ticket)){disconnect.run();return;}
                abort=disconnect;
                if(disconnect!=null&&!alive(c,ticket))stopTransport();
            }
            public void update(long sent){
                long now=SystemClock.elapsedRealtime();
                if(now-last>=180){last=now;post(c,ticket,()->progress=size==0?100:(int)Math.min(100,100*sent/size));}
            }
        };
    }
    private void finishOffer(String message){
        if(staged!=null){staged.delete();staged=null;}
        offeredId="";outgoing=null;fileBusy=false;progress=-1;fileStatus=message;
    }
    private void cancelForeign(Connection c,String id){
        try{interrupt.execute(()->{try{c.cancelFile(id);}catch(Exception ignored){}});}catch(RejectedExecutionException ignored){}
    }
    private void cancel(){
        if(!FILES.equals(module))return;
        if(peer!=null&&incoming!=null&&offeredId.isEmpty())cancelForeign(peer,incoming.id());
        reset(true);fileStatus="Передача отменена";schedule(500);
    }
    void put(JSONObject o)throws JSONException{
        boolean clip=CLIP.equals(module),files=FILES.equals(module);
        o.put("clipboardAvailable",clip&&usable&&clipAllowed&&!clipBusy)
            .put("clipboardStatus",clip?clipStatus:"").put("clipboardText",clip?clipText:"")
            .put("clipboardDraft",clip?draft:"").put("clipboardDraftSeq",draftSeq)
            .put("filesAvailable",files&&usable&&fileAllowed).put("fileMaxBytes",files?cap:0)
            .put("fileStatus",files?fileStatus:"").put("fileProgress",files?progress:-1)
            .put("fileBusy",files&&(fileBusy||!offeredId.isEmpty()||picker!=null))
            .put("incomingFileName",files&&incoming!=null?incoming.name():"")
            .put("incomingFileSize",files&&incoming!=null?incoming.size():-1)
            .put("incomingFileId",files&&incoming!=null?incoming.id():"")
            .put("outgoingFileName",files&&outgoing!=null?outgoing.name():"");
    }
}
