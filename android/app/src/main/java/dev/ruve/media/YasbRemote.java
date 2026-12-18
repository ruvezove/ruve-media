package dev.ruve.media;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

final class YasbRemote {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Runnable changed,tick=this::poll;
    private volatile Connection peer;
    private volatile long epoch;
    private volatile boolean active;
    private boolean opened,busy,polling,old;
    private String route="",status="";
    private YasbWire current=YasbWire.unavailable();
    private long sampled=-1;

    YasbRemote(Runnable changed){this.changed=changed;}
    void open(boolean enabled){
        if(opened==enabled)return;
        opened=enabled;clear();
        if(active&&enabled)schedule(0);
    }
    void configure(Connection c,String stamp,boolean foreground){
        boolean should=c!=null&&c.token!=null&&foreground&&opened;
        if(c!=peer||!stamp.equals(route)||active!=should){
            clear();peer=c;route=stamp;active=should;
            if(active)schedule(25);
        }
    }
    void stop(){active=false;clear();}
    void close(){stop();worker.shutdownNow();}
    private void clear(){
        epoch++;busy=false;polling=false;old=false;status="";current=YasbWire.unavailable();sampled=-1;
        main.removeCallbacks(tick);
    }
    private boolean alive(Connection c,long ticket){return active&&c==peer&&epoch==ticket;}
    private void schedule(long delay){main.removeCallbacks(tick);if(active&&!old)main.postDelayed(tick,delay);}
    private void poll(){
        if(!active||!opened||old||busy||polling)return;
        var c=peer;long ticket=epoch;polling=true;
        worker.execute(()->{
            YasbWire state=YasbWire.unavailable();boolean unsupported=false;
            try{if(!alive(c,ticket))return;state=YasbWire.parse(c.yasbStatus());}
            catch(Connection.Response ex){unsupported=ex.status==404;}
            catch(Exception ignore){}
            YasbWire seen=state;boolean legacy=unsupported;
            main.post(()->{
                if(!alive(c,ticket))return;
                polling=false;old=legacy;
                if(!busy){current=seen;sampled=SystemClock.elapsedRealtime();status=seen.available()?"":"Интеграция недоступна";}
                if(!busy)schedule(1900);
                changed.run();
            });
        });
    }
    void set(String payload){
        String[] values=payload.split("\\|",-1);long now=SystemClock.elapsedRealtime();
        if(!active||busy||!current.available()||values.length!=2||!current.revision().equals(values[0])||
           !("0".equals(values[1])||"1".equals(values[1]))||sampled<0||now<sampled||now-sampled>6000)return;
        boolean target="1".equals(values[1]);
        if(target==current.power())return;
        var c=peer;long ticket=epoch;String rev=current.revision();
        busy=true;sampled=-1;status="Жду подтверждения YASB…";changed.run();
        worker.execute(()->{
            YasbWire exact=YasbWire.unavailable();
            try{if(!alive(c,ticket))return;exact=YasbWire.parse(c.setYasbPower(target,rev));}catch(Exception ignore){}
            YasbWire confirmed=exact;
            main.post(()->{
                if(!alive(c,ticket))return;
                busy=false;polling=false;current=confirmed;sampled=SystemClock.elapsedRealtime();
                status=confirmed.available()&&confirmed.power()==target?"Изменение подтверждено YASB":"Изменение не подтверждено";
                schedule(0);changed.run();
            });
        });
    }
    void put(JSONObject m)throws org.json.JSONException{
        m.put("yasbAvailable",opened&&active&&current.available()&&!old)
            .put("yasbPowerEnabled",opened&&current.power()).put("yasbBusy",opened&&busy)
            .put("yasbRevision",opened&&active?current.revision():"")
            .put("yasbStatus",opened?status:"");
    }
}
