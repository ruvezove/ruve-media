package dev.ruve.media;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

final class PhoneNoticeRemote implements AutoCloseable {
    private final Context context;
    private final Runnable changed;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Runnable tick=this::poll;
    private final Map<String,String> choices=new LinkedHashMap<>();
    private final Set<String> allowed=new LinkedHashSet<>();
    private Connection peer;
    private String stamp="", run;
    private boolean opened,foreground,opted,watch,busy,closed;
    private String pending, status="";
    private long noted;
    private volatile int epoch;
    PhoneNoticeRemote(Context context,Runnable changed){this.context=context;this.changed=changed;}
    private long now(){return SystemClock.elapsedRealtime();}
    private boolean grant(){
        NotificationManager nm=context.getSystemService(NotificationManager.class);
        return android.os.Build.VERSION.SDK_INT>=27&&nm!=null&&nm.isNotificationListenerAccessGranted(
          new ComponentName(context,PhoneNoticePermission.class));
    }
    private boolean personalProfile(){
        UserManager users=context.getSystemService(UserManager.class);
        return users!=null&&users.isSystemUser()&&!users.isManagedProfile()
            &&(Build.VERSION.SDK_INT<31||!UserManager.isHeadlessSystemUserMode());
    }
    boolean permissionUi(){return opened&&foreground&&personalProfile()&&Build.VERSION.SDK_INT>=27;}
    private boolean unlocked(){
        PowerManager p=context.getSystemService(PowerManager.class);
        KeyguardManager k=context.getSystemService(KeyguardManager.class);
        return p!=null&&p.isInteractive()&&k!=null&&!k.isKeyguardLocked();
    }
    private boolean ready(){
        return !closed&&opened&&foreground&&personalProfile()&&peer!=null&&peer.bluetooth==null&&opted&&!allowed.isEmpty()&&grant()&&unlocked();
    }
    private void clear(){
        epoch++;watch=false;pending=null;run=null;main.removeCallbacks(tick);PhoneNoticePermission.detach(this);
    }
    void configure(Connection next,String route,boolean fg){
        if(peer!=next||!stamp.equals(route)||foreground!=fg){
            if(peer!=next||!stamp.equals(route)){opted=false;allowed.clear();status="";}
            clear();peer=next;stamp=route;foreground=fg;schedule();
        }
    }
    void open(boolean open){
        if(opened==open)return;
        opened=open;
        if(!open){clear();opted=false;allowed.clear();choices.clear();status="";}
        else {
            choices.clear();
            var pm=context.getPackageManager();
            for(var r:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)){
                if(r.activityInfo==null||r.activityInfo.applicationInfo==null)continue;
                var app=r.activityInfo.applicationInfo;
                boolean system=(app.flags&(ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))!=0;
                if(!PhoneNoticePolicy.eligibleApp(app.packageName,system,context.getPackageName().equals(app.packageName)))continue;
                String label=PhoneNoticePolicy.alias(String.valueOf(r.loadLabel(pm)));
                if(!label.trim().isEmpty())choices.putIfAbsent(app.packageName,label);
                if(choices.size()>=160)break;
            }
        }
    }
    void command(String verb,String value){
        if(!opened||!foreground)return;
        if("notices-toggle-app".equals(verb)&&choices.containsKey(value)){
            if(!allowed.remove(value)&&allowed.size()<8)allowed.add(value);
            clear();schedule();
        }else if("notices-enable".equals(verb)&&stamp.equals(value)&&peer!=null&&peer.bluetooth==null&&!allowed.isEmpty()&&grant()&&unlocked()&&personalProfile()){ 
            opted=true;clear();schedule();
        }else if("notices-disable".equals(verb)){opted=false;clear();status="";}
    }
    void disconnected(){clear();status="Доступ Android недоступен.";schedule();changed.run();}
    void posted(String pkg,UserHandle user,boolean publicVisibility,int flags,String category){
        if(!watch||!PhoneNoticePolicy.eligibleEvent(foreground,grant(),unlocked(),android.os.Process.myUserHandle().equals(user),
            allowed.contains(pkg),publicVisibility,(flags&Notification.FLAG_ONGOING_EVENT)!=0,
            (flags&Notification.FLAG_GROUP_SUMMARY)!=0,category))return;
        String label=choices.get(pkg);
        if(label!=null){pending=label;noted=now();}
    }
    private void schedule(){
        if(ready()&&!busy){main.removeCallbacks(tick);main.postDelayed(tick,1000);}
    }
    private void poll(){
        if(!ready()){clear();status="";changed.run();return;}
        String signal=watch&&now()-noted<PhoneNoticePolicy.MAX_AGE_MS?pending:null;
        pending=null;
        if(run==null)run=UUID.randomUUID().toString().replace("-","");
        Connection connection=peer;int expected=epoch;String current=run;
        busy=true;
        io.execute(()->{
            JSONObject result=null;
            if(expected==epoch)
                try{result=connection.phoneNoticeReport(new JSONObject().put("run",current).put("app",signal==null?JSONObject.NULL:signal),
                    ()->expected==epoch&&grant()&&unlocked()&&personalProfile());}
                catch(Exception ignored){}
            final JSONObject response=result;
            main.post(()->{
                busy=false;
                if(expected==epoch&&ready()){
                    watch=response!=null&&response.optBoolean("watch");
                    if(watch)PhoneNoticePermission.attach(this);
                    else {PhoneNoticePermission.detach(this);pending=null;}
                    status=response==null?"ПК не подтвердил режим.":watch?"Окно уведомлений на ПК открыто.":"Открой окно уведомлений на ПК.";
                    changed.run();
                }
                schedule();
            });
        });
    }
    void state(JSONObject state)throws JSONException {
        if(opted&&!grant()){opted=false;clear();status="";}
        state.put("phoneNoticeOpted",opted).put("phoneNoticeGranted",grant())
             .put("phoneNoticePermissionUi",permissionUi())
             .put("phoneNoticeReady",peer!=null&&peer.bluetooth==null&&foreground&&personalProfile()&&!allowed.isEmpty()&&grant()).put("phoneNoticeStatus",peer!=null&&peer.bluetooth!=null?"Для уведомлений выберите подключение Local или Tailscale.":status);
        if(!opened)return;
        JSONArray a=new JSONArray();
        for(var e:choices.entrySet())a.put(new JSONObject().put("id",e.getKey()).put("label",e.getValue()).put("active",allowed.contains(e.getKey())));
        state.put("phoneNoticeApps",a);
    }
    @Override public void close(){closed=true;open(false);clear();io.shutdownNow();}
}
