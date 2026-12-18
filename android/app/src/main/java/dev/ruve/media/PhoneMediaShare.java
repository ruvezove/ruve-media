package dev.ruve.media;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.provider.Settings;
import org.json.JSONArray;
import org.json.JSONObject;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

final class PhoneMediaShare {
    static final int MAX_SOURCES=24;
    private static final Pattern SOURCE_ID=Pattern.compile("[a-f0-9]{32}");
    private final Context context;
    private final ComponentName component;
    private final MediaSessionManager sessions;
    private final Map<MediaSession.Token,String> sourceIds=new LinkedHashMap<>();
    private final Map<String,String> labels=new LinkedHashMap<>();
    private final LinkedHashSet<String> executed=new LinkedHashSet<>();
    private MediaSession.Token selectedToken,token;
    private String selectedId,activeId,track,lease;

    PhoneMediaShare(Context context){
        this.context=context.getApplicationContext();
        component=new ComponentName(this.context,PhoneMediaPermission.class);
        sessions=context.getSystemService(MediaSessionManager.class);
    }
    boolean allowed(){
        if(Build.VERSION.SDK_INT>=27){
            NotificationManager manager=context.getSystemService(NotificationManager.class);
            return manager!=null&&manager.isNotificationListenerAccessGranted(component);
        }
        String value=Settings.Secure.getString(context.getContentResolver(),"enabled_notification_listeners");
        if(value!=null)for(String name:value.split(":"))if(component.equals(ComponentName.unflattenFromString(name)))return true;
        return false;
    }
    static boolean isSourceId(String value){return value!=null&&SOURCE_ID.matcher(value).matches();}
    static final class Snapshot {
        private final JSONObject state;
        private final JSONArray sources;
        private final String selectedId;
        Snapshot(JSONObject state,JSONArray sources,String selectedId){
            this.state=state;this.sources=sources;this.selectedId=selectedId;
        }
        JSONObject body()throws Exception{
            return new JSONObject().put("state",state==null?JSONObject.NULL:state).put("sharing",true)
                .put("sources",sources).put("sourceMode",selectedId==null?"auto":"manual")
                .put("selectedSourceId",selectedId==null?JSONObject.NULL:selectedId);
        }
    }
    private void clearLease(){token=null;activeId=null;track=null;lease=null;}
    synchronized void clear(){
        clearLease();selectedId=null;selectedToken=null;sourceIds.clear();labels.clear();executed.clear();
    }
    private List<MediaController> controllers(){
        if(!allowed()){clear();throw new SecurityException("Media session access unavailable");}
        ArrayList<MediaController> result=new ArrayList<>();
        if(sessions==null)return result;
        HashSet<MediaSession.Token> seen=new HashSet<>();
        for(MediaController c:sessions.getActiveSessions(component)){
            if(c==null||context.getPackageName().equals(c.getPackageName())||!seen.add(c.getSessionToken()))continue;
            if(result.size()<MAX_SOURCES)result.add(c);
            else if(c.getSessionToken().equals(selectedToken))result.set(MAX_SOURCES-1,c);
        }
        return result;
    }
    private MediaController current(List<MediaController> list){
        if(selectedToken!=null)return find(list,selectedToken);
        MediaController fallback=null;
        for(MediaController c:list){
            PlaybackState s=c.getPlaybackState();
            if(s==null||s.getState()==PlaybackState.STATE_NONE||s.getState()==PlaybackState.STATE_ERROR)continue;
            if(s.getState()==PlaybackState.STATE_PLAYING||s.getState()==PlaybackState.STATE_BUFFERING)return c;
            if(fallback==null)fallback=c;
        }
        return fallback;
    }
    private static MediaController find(List<MediaController> list,MediaSession.Token target){
        for(MediaController c:list)if(Objects.equals(c.getSessionToken(),target))return c;
        return null;
    }
    private static String display(String value,int limit){
        if(value==null)return "";
        StringBuilder result=new StringBuilder();
        for(int i=0;i<value.length();){
            int c=value.codePointAt(i),n=Character.charCount(c);
            if(result.length()+n>limit)break;
            i+=n;
            int type=Character.getType(c);
            if(!Character.isISOControl(c)&&type!=Character.FORMAT&&type!=Character.SURROGATE)result.appendCodePoint(c);
        }
        return result.toString().trim();
    }
    private String label(MediaController c){
        String value="";
        try{
            PackageManager pm=context.getPackageManager();
            // This query resolves only the package that provided this active session, never an app list.
            value=display(pm.getApplicationLabel(pm.getApplicationInfo(c.getPackageName(),0)).toString(),72);
        }catch(PackageManager.NameNotFoundException|RuntimeException ignored){}
        return value.isEmpty()?"Медиаплеер":value;
    }
    static String state(int v){
        switch(v){
            case PlaybackState.STATE_PLAYING:return "Playing";
            case PlaybackState.STATE_BUFFERING:return "Buffering";
            case PlaybackState.STATE_STOPPED:return "Stopped";
            default:return "Paused";
        }
    }
    private static int mask(long actions){
        int m=0;
        if((actions&PlaybackState.ACTION_PLAY)!=0)m|=1;
        if((actions&PlaybackState.ACTION_PAUSE)!=0)m|=2;
        if((actions&PlaybackState.ACTION_SKIP_TO_PREVIOUS)!=0)m|=4;
        if((actions&PlaybackState.ACTION_SKIP_TO_NEXT)!=0)m|=8;
        if((actions&PlaybackState.ACTION_STOP)!=0)m|=16;
        return m;
    }
    private static String metadata(MediaMetadata m,String key){return m==null?"":display(m.getString(key),160);}
    private static String key(MediaMetadata m){
        return m==null?"":identity(m.getLong(MediaMetadata.METADATA_KEY_DURATION),m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
            m.getString(MediaMetadata.METADATA_KEY_TITLE),m.getString(MediaMetadata.METADATA_KEY_ARTIST),
            m.getString(MediaMetadata.METADATA_KEY_ALBUM));
    }
    // Compare exact length-prefixed metadata; display normalization must not merge two distinct tracks.
    static String identity(long duration,String... fields){
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            for(String value:fields){
                int length=value==null?-1:value.length();
                for(int shift=24;shift>=0;shift-=8)digest.update((byte)(length>>>shift));
                if(value!=null)for(int i=0;i<length;i++){
                    char unit=value.charAt(i);
                    digest.update((byte)(unit>>>8));digest.update((byte)unit);
                }
            }
            for(int shift=56;shift>=0;shift-=8)digest.update((byte)(duration>>>shift));
            byte[] bytes=digest.digest();StringBuilder hex=new StringBuilder(bytes.length*2);
            String digits="0123456789abcdef";
            for(byte item:bytes){hex.append(digits.charAt((item>>>4)&15));hex.append(digits.charAt(item&15));}
            return hex.toString();
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    synchronized Snapshot snapshot()throws Exception{
        List<MediaController> list=controllers();
        LinkedHashMap<MediaSession.Token,String> available=new LinkedHashMap<>();
        LinkedHashMap<String,String> currentLabels=new LinkedHashMap<>();
        LinkedHashMap<String,Integer> nameCounts=new LinkedHashMap<>();
        JSONArray sources=new JSONArray();
        for(MediaController c:list){
            MediaSession.Token t=c.getSessionToken();
            String id=sourceIds.get(t);
            if(id==null)id=t.equals(selectedToken)?selectedId:UUID.randomUUID().toString().replace("-","");
            if(id==null)continue;
            available.put(t,id);
            String name=labels.containsKey(id)?labels.get(id):label(c);
            currentLabels.put(id,name);
            int number=nameCounts.containsKey(name)?nameCounts.get(name)+1:1;
            nameCounts.put(name,number);
            sources.put(new JSONObject().put("id",id).put("label",number==1?name:name+" · "+number));
        }
        sourceIds.clear();sourceIds.putAll(available);labels.clear();labels.putAll(currentLabels);
        return new Snapshot(readSelected(current(list)),sources,selectedId);
    }
    private JSONObject readSelected(MediaController c)throws Exception{
        if(c==null){clearLease();return null;}
        PlaybackState s=c.getPlaybackState();
        String source=sourceIds.get(c.getSessionToken());
        if(s==null||s.getState()==PlaybackState.STATE_NONE||s.getState()==PlaybackState.STATE_ERROR||source==null){
            clearLease();return null;
        }
        MediaMetadata metadata=c.getMetadata();
        String currentTrack=key(metadata);
        if(!Objects.equals(token,c.getSessionToken())||!Objects.equals(track,currentTrack)||!Objects.equals(activeId,source)){
            token=c.getSessionToken();track=currentTrack;activeId=source;lease=UUID.randomUUID().toString();
        }
        return new JSONObject().put("session",lease).put("sourceId",source)
            .put("title",metadata(metadata,MediaMetadata.METADATA_KEY_TITLE))
            .put("artist",metadata(metadata,MediaMetadata.METADATA_KEY_ARTIST))
            .put("playback",state(s.getState())).put("actions",mask(s.getActions()));
    }
    synchronized JSONObject report()throws Exception{return snapshot().state;}
    private static boolean commandId(String value){
        if(value.length()!=36)return false;
        try{return UUID.fromString(value).toString().equalsIgnoreCase(value);}catch(IllegalArgumentException ignored){return false;}
    }
    private void remember(String id){
        if(executed.size()==64)executed.remove(executed.iterator().next());
        executed.add(id);
    }
    synchronized void perform(JSONObject command){
        if(command==null)return;
        String id=command.optString("id"),action=command.optString("action");
        if(!commandId(id)||executed.contains(id))return;
        if("source".equals(action)){
            if(!command.has("sourceId"))return;
            List<MediaController> list=controllers();
            if(command.isNull("sourceId")){selectedToken=null;selectedId=null;clearLease();remember(id);return;}
            String next=command.optString("sourceId");
            if(!isSourceId(next))return;
            for(MediaController c:list)if(next.equals(sourceIds.get(c.getSessionToken()))){
                selectedToken=c.getSessionToken();selectedId=next;clearLease();remember(id);return;
            }
            return;
        }
        if(lease==null||!lease.equals(command.optString("session")))return;
        String expected=command.optString("sourceId","");
        if(expected.isEmpty()?selectedId!=null:!expected.equals(activeId))return;
        MediaController c=current(controllers());
        if(c==null||!Objects.equals(token,c.getSessionToken())||!Objects.equals(track,key(c.getMetadata())))return;
        PlaybackState state=c.getPlaybackState();
        if(state==null)return;
        int mask=mask(state.getActions());
        MediaController.TransportControls controls=c.getTransportControls();
        switch(action){
            case "play":if((mask&1)==0)return;controls.play();break;
            case "pause":if((mask&2)==0)return;controls.pause();break;
            case "previous":if((mask&4)==0)return;controls.skipToPrevious();break;
            case "next":if((mask&8)==0)return;controls.skipToNext();break;
            case "stop":if((mask&16)==0)return;controls.stop();break;
            default:return;
        }
        remember(id);
    }
}
