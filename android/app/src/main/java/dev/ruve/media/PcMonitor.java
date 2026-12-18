package dev.ruve.media;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.*;
import java.util.concurrent.*;

final class PcMonitor implements AutoCloseable {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Runnable changed, tick=this::poll;
    private Connection peer;
    private String stamp="", status="";
    private JSONObject sample;
    private boolean visible, active, busy, closed;
    private int generation;
    private long lastStarted=-1000;
    PcMonitor(Runnable changed){this.changed=changed;}
    private void reset(){
        generation++;main.removeCallbacks(tick);sample=null;status="";
    }
    void open(boolean visible){
        if(this.visible==visible)return;
        this.visible=visible;reset();
        if(visible)schedule();
    }
    void configure(Connection c,String route,boolean active){
        if(peer!=c||!stamp.equals(route)||this.active!=active){
            reset();peer=c;stamp=route;this.active=active;
            if(visible)schedule();
        }
    }
    void pause(){configure(peer,stamp,false);}
    private void schedule(){
        if(!closed&&visible&&active&&peer!=null&&!busy){
            main.removeCallbacks(tick);
            main.postDelayed(tick,Math.max(0,1000-(SystemClock.elapsedRealtime()-lastStarted)));
        }
    }
    private void poll(){
        if(closed||!visible||!active||peer==null||busy)return;
        if(SystemClock.elapsedRealtime()-lastStarted<1000){schedule();return;}
        busy=true;lastStarted=SystemClock.elapsedRealtime();
        int valid=generation;Connection c=peer;
        io.execute(()->{
            JSONObject result=null;String message="";
            try {
                result=c.monitor();
                if(!result.optBoolean("enabled")){result=null;message="Мониторинг отключён на ПК.";}
            }catch(Connection.Response e){
                message=e.status==404?"Этот мост не поддерживает мониторинг.":"Мониторинг ПК недоступен.";
            }catch(Exception e){message="Не удалось прочитать показатели ПК.";}
            JSONObject data=result;String note=message;
            main.post(()->{
                busy=false;
                if(!closed&&valid==generation&&visible&&active){sample=data;status=note;changed.run();}
                schedule();
            });
        });
    }
    void state(JSONObject out)throws JSONException{
        if(!visible)return;
        out.put("monitorStatus",status.isBlank()&&sample==null?(active?"Получаю показатели…":"Нет связи с ПК."):status);
        if(sample!=null)out.put("monitorSample",sample);
    }
    @Override public void close(){closed=true;reset();io.shutdownNow();}
}

