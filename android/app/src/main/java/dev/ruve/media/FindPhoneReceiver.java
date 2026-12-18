package dev.ruve.media;

import android.app.NotificationManager;
import android.app.KeyguardManager;
import android.os.PowerManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONObject;

/** Main-thread only. No background service, alarm, notification-policy access or inbound listener. */
final class FindPhoneReceiver implements AutoCloseable {
    private final Context context;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final FindPhonePolicy policy=new FindPhonePolicy();
    private String run;
    private Ringtone tone;
    private final Runnable tick=this::watch;
    FindPhoneReceiver(Context context){this.context=context.getApplicationContext();}
    private static long now(){return SystemClock.elapsedRealtime();}
    private boolean audible(){
        try{
        AudioManager audio=context.getSystemService(AudioManager.class);
        NotificationManager nm=context.getSystemService(NotificationManager.class);
        KeyguardManager keyguard=context.getSystemService(KeyguardManager.class);
        PowerManager power=context.getSystemService(PowerManager.class);
        return keyguard!=null&&!keyguard.isKeyguardLocked()&&power!=null&&power.isInteractive()&&audio!=null&&nm!=null&&audio.getRingerMode()==AudioManager.RINGER_MODE_NORMAL&&
            audio.getStreamVolume(AudioManager.STREAM_RING)>0&&nm.getCurrentInterruptionFilter()==NotificationManager.INTERRUPTION_FILTER_ALL;
        }catch(RuntimeException unavailable){return false;}
    }
    // Caller supplies a fresh, unguessable run ID for each currently foreground approved profile.
    void activate(String profile,String sessionRun){
        if(sessionRun==null||!sessionRun.matches("[a-f0-9]{32}")){close();return;}
        run=sessionRun;apply(policy.activate(profile,sessionRun));
    }
    void receive(JSONObject response,long requestElapsed){
        if(response==null||run==null)return;
        apply(policy.receive(response.optString("run"),response.optString("id"),response.optString("action"),
            requestElapsed,now(),audible()));
    }
    private void apply(FindPhonePolicy.Action action){
        if(action==FindPhonePolicy.Action.STOP){silence();return;}
        if(action!=FindPhonePolicy.Action.START)return;
        try{
            Uri sound=RingtoneManager.getActualDefaultRingtoneUri(context,RingtoneManager.TYPE_RINGTONE);
            if(sound!=null)tone=RingtoneManager.getRingtone(context,sound);
            if(tone==null){policy.stop();return;}
            tone.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            if(Build.VERSION.SDK_INT>=28)tone.setLooping(true);
            tone.play();ui.postDelayed(tick,250);
        }catch(RuntimeException e){policy.stop();silence();}
    }
    private void watch(){
        apply(policy.timeout(now(),audible()));
        if(tone!=null&&Build.VERSION.SDK_INT<28&&!tone.isPlaying()){apply(policy.stop());return;}
        if(tone!=null)ui.postDelayed(tick,250);
    }
    private void silence(){
        ui.removeCallbacks(tick);if(tone!=null){try{tone.stop();}catch(RuntimeException ignored){}tone=null;}
    }
    void stop(){apply(policy.stop());}
    JSONObject report()throws Exception{
        if(run==null)return new JSONObject().put("enabled",false);
        Intent battery=context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        JSONObject result=new JSONObject().put("enabled",true).put("run",run)
            .put("ringing",policy.ringing()&&tone!=null&&tone.isPlaying()).put("audible",audible());
        if(battery!=null){
            int level=battery.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),scale=battery.getIntExtra(BatteryManager.EXTRA_SCALE,0);
            int status=battery.getIntExtra(BatteryManager.EXTRA_STATUS,BatteryManager.BATTERY_STATUS_UNKNOWN);
            if(level>=0&&scale>0&&level<=scale)result.put("battery",Math.round(100f*level/scale));
            if(status!=BatteryManager.BATTERY_STATUS_UNKNOWN)
                result.put("charging",status==BatteryManager.BATTERY_STATUS_CHARGING||status==BatteryManager.BATTERY_STATUS_FULL);
        }
        return result;
    }
    @Override public void close(){run=null;apply(policy.activate(null,null));silence();}
}

