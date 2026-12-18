package dev.ruve.media;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

final class FindPhoneRemote implements AutoCloseable {
    private final FindPhoneReceiver receiver;
    private final Runnable changed;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final FindPhoneConsent consent;
    private final Runnable tick=this::poll;
    private Connection peer;
    private String profile, stamp="", run, status="";
    private boolean active, busy, closed, ringing, audible;
    private volatile int epoch;
    private long last=-1000;
    FindPhoneRemote(Context ctx,Runnable changed){
        receiver=new FindPhoneReceiver(ctx);
        this.changed=changed;
        var prefs=ctx.getApplicationContext().getSharedPreferences("find-phone-per-pc",Context.MODE_PRIVATE);
        consent=new FindPhoneConsent(new FindPhoneConsent.Choices(){
            @Override public boolean declined(String profile){return prefs.getBoolean(profile,false);}
            @Override public void setDeclined(String profile,boolean declined){
                if(declined)prefs.edit().putBoolean(profile,true).apply();
                else prefs.edit().remove(profile).apply();
            }
        });
    }
    private void reset(){
        epoch++;run=null;receiver.close();ringing=false;status="";main.removeCallbacks(tick);
    }
    void configure(Connection c,String id,String stamp,boolean active){
        if(peer!=c||!Objects.equals(profile,id)||!this.stamp.equals(stamp)||this.active!=active){
            reset();peer=c;profile=id;this.stamp=stamp;this.active=active;schedule();
        }
    }
    void pause(){configure(peer,profile,stamp,false);}
    void forget(String id){
        consent.forget(id);
        if(Objects.equals(profile,id))configure(null,null,"",false);
    }
    private boolean paired(){return peer!=null&&peer.token!=null&&FindPhoneConsent.validProfile(profile);}
    private boolean opted(){return consent.enabled(profile,paired());}
    void command(String action,String value){
        if(closed||!stamp.equals(value)||!paired())return;
        if("findphone-enable".equals(action)&&active){consent.setEnabled(profile,true);reset();schedule();}
        else if("findphone-disable".equals(action)){consent.setEnabled(profile,false);reset();}
        else if("findphone-stop".equals(action)){reset();schedule();}
    }
    private void schedule(){
        if(closed||!active||!opted()||peer==null||busy)return;
        main.removeCallbacks(tick);main.postDelayed(tick,Math.max(0,1000-(SystemClock.elapsedRealtime()-last)));
    }
    private void activate(){
        run=UUID.randomUUID().toString().replace("-","");
        receiver.activate(profile,run);
    }
    private void poll(){
        if(closed||!active||!opted()||peer==null||busy)return;
        if(SystemClock.elapsedRealtime()-last<1000){schedule();return;}
        JSONObject report;
        try{
            boolean previous=audible;
            if(run==null){activate();report=receiver.report();}
            else {
                report=receiver.report();
                if(previous!=report.optBoolean("audible")){reset();activate();report=receiver.report();}
            }
            audible=report.optBoolean("audible");ringing=report.optBoolean("ringing");
            report.remove("enabled");
            if(!report.has("battery"))report.put("battery",JSONObject.NULL);
            if(!report.has("charging"))report.put("charging",JSONObject.NULL);
        }catch(Exception e){reset();status="Состояние телефона недоступно.";changed.run();schedule();return;}
        final JSONObject outbound=report;
        final Connection c=peer; final int expected=epoch;final String visit=run;
        final long sent=SystemClock.elapsedRealtime();last=sent;busy=true;
        io.execute(()->{
            JSONObject reply=null;try{if(expected==epoch)reply=c.findPhoneReport(outbound,()->expected==epoch);}catch(Exception ignored){}
            JSONObject response=reply;
            main.post(()->{
                busy=false;
                if(!closed&&expected==epoch&&active&&Objects.equals(visit,run)){
                    if(response==null||!response.optBoolean("enabled")){
                        reset();status=response==null?"ПК не подтвердил режим поиска.":"Поиск отключён на ПК.";
                    }else{
                        status=audible?"Готово к поиску с ПК.":"Телефон в беззвучном режиме или «Не беспокоить».";
                        JSONObject command=response.optJSONObject("command");
                        if(command!=null&&"find-phone-stop".equals(command.optString("action"))&&visit.equals(command.optString("run"))&&command.optString("id").matches("[a-f0-9]{32}")&&SystemClock.elapsedRealtime()-sent<=FindPhonePolicy.COMMAND_WINDOW_MS){
                            receiver.receive(command,sent);reset();
                        }else receiver.receive(command,sent);
                        try{ringing=receiver.report().optBoolean("ringing");}catch(Exception ignored){}
                    }
                    changed.run();
                }
                schedule();
            });
        });
    }
    void state(JSONObject out)throws JSONException{
        out.put("findPhoneOpted",opted()).put("findPhoneRinging",ringing).put("findPhoneReady",active&&paired())
           .put("findPhoneStatus",status);
    }
    @Override public void close(){closed=true;reset();io.shutdownNow();}
}


