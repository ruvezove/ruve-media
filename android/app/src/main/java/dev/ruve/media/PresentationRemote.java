package dev.ruve.media;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Requests only from an open presentation screen, with at most one read and one command queued. */
final class PresentationRemote {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Runnable changed,tick=this::poll;
    private volatile Connection peer;
    private volatile int epoch;
    private boolean pending,polling;
    private PresentationWire state=PresentationWire.state("checking");
    private String key="",feedback="";
    private long sampled=-1,feedbackUntil;
    private final Runnable clearFeedback=this::expireFeedback;

    PresentationRemote(Runnable changed){this.changed=changed;}
    void show(Connection c,String capability){
        if(c==null||!"enabled".equals(capability)){
            if(peer!=null||!state.status.equals(capability))reset(null,capability);
            return;
        }
        if(peer==c)return;
        reset(c,"checking");schedule(0);
    }
    void hide(){if(peer!=null||!"checking".equals(state.status))reset(null,"checking");}
    void close(){hide();io.shutdownNow();}
    private void reset(Connection c,String status){
        epoch++;peer=c;pending=false;polling=false;state=PresentationWire.state(status);sampled=-1;key="";feedback="";feedbackUntil=0;
        main.removeCallbacks(tick);main.removeCallbacks(clearFeedback);changed.run();
    }
    private void schedule(long when){
        main.removeCallbacks(tick);
        if(peer!=null)main.postDelayed(tick,when);
    }
    private void apply(PresentationWire update,long now){
        if(!Objects.equals(state.token,update.token)||(key.isEmpty()&&update.token!=null))
            key=update.token==null?"":UUID.randomUUID().toString();
        state=update;sampled=now;
        if(feedbackUntil<now)feedback="";
        changed.run();
    }
    private void poll(){
        Connection c=peer;
        if(c==null||pending||polling)return;
        int ticket=epoch;polling=true;
        io.execute(()->{
            PresentationWire snapshot=PresentationWire.state("offline");
            try{if(peer==c&&epoch==ticket)snapshot=PresentationWire.parse(c.presentationStatus());}
            catch(Connection.Response e){
                snapshot=PresentationWire.state(e.status==404?"old":e.status==401||e.status==403?"auth":"offline");
            }catch(Exception ignored){}
            PresentationWire result=snapshot;
            main.post(()->{
                if(peer!=c||epoch!=ticket)return;
                polling=false;
                if(!pending)apply(result,SystemClock.elapsedRealtime());
                if(!pending&&!"old".equals(result.status)&&!"auth".equals(result.status))
                    schedule(c.bluetooth==null?1100:1800);
            });
        });
    }
    void command(String action,String expected){
        Connection c=peer;
        long now=SystemClock.elapsedRealtime();
        String decision=PresentationAttempt.decide(c!=null,pending,state.permits(action),state.status,key,expected,sampled,now);
        if(!PresentationAttempt.SEND.equals(decision)){
            note(switch(decision){
                case PresentationAttempt.BUSY -> "Команда отправляется…";
                case PresentationAttempt.NO_LINK -> "Нет связи с ПК";
                case PresentationAttempt.NO_SHOW -> "Нет активного показа";
                default -> "Команда недоступна";
            },now);
            return;
        }
        String show=state.token;int ticket=epoch;
        pending=true;key="";sampled=-1;
        note("Команда отправляется…",now);
        io.execute(()->{
            int status=0;
            try{if(peer==c&&epoch==ticket)c.presentationAction(action,show);else return;}
            catch(Connection.Response e){status=e.status;}
            catch(Exception e){status=-1;}
            final int result=status;
            main.post(()->{
                if(peer!=c||epoch!=ticket)return;
                pending=false;polling=false;
                if(result!=0){
                    long completed=SystemClock.elapsedRealtime();
                    setFeedback(result==-1?"Нет связи с ПК":"Команда недоступна",completed);
                    apply(PresentationWire.state(result==401||result==403?"auth":result==-1?"offline":"unavailable"),completed);
                }else{note("Команда передана",SystemClock.elapsedRealtime());}
                if(result!=401&&result!=403)schedule(0);
            });
        });
    }
    private void expireFeedback(){
        if(SystemClock.elapsedRealtime()>=feedbackUntil&&!feedback.isEmpty()){
            feedback="";changed.run();
        }
    }
    private void setFeedback(String text,long now){
        feedback=text;feedbackUntil=now+2400;
        main.removeCallbacks(clearFeedback);main.postDelayed(clearFeedback,2400);
    }
    private void note(String text,long now){
        setFeedback(text,now);changed.run();
    }
    JSONObject put(JSONObject model)throws org.json.JSONException{
        return model.put("presentationStatus",state.status).put("presentationProvider",state.provider)
            .put("presentationPrevious",!pending&&state.previous).put("presentationNext",!pending&&state.next)
            .put("presentationPosition",state.position).put("presentationCount",state.count)
            .put("presentationKey",key).put("presentationPending",pending).put("presentationFeedback",feedback);
    }
}
