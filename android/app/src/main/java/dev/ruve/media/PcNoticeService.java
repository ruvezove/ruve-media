package dev.ruve.media;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.*;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PcNoticeService extends Service {
    static final String START="dev.ruve.media.PC_NOTICE_START";
    static final String STOP="dev.ruve.media.PC_NOTICE_STOP";
    private static final String ACTION="dev.ruve.media.PC_NOTICE_ACTION", CHANNEL="ruve_pc_playback_controls";
    private static final int NOTICE=57231, ALERT=57232;
    private static final long LOSS_LIMIT=NoticeRecovery.GRACE_MS;
    private static volatile boolean enabled,activityForeground;
    private static volatile PcNoticeService current;
    static void foreground(boolean active){
        activityForeground=active;
        PcNoticeService s=current;if(s!=null&&!active)s.main.post(()->s.schedule(20));
    }
    static void activityState(Connection origin,JSONObject report,long requested,long sampled){
        PcNoticeService s=current;
        if(s!=null)s.main.post(()->s.applyShared(origin,report,requested,sampled));
    }
    static void activityCover(Connection origin,String track,String id,Bitmap bitmap){
        PcNoticeService s=current;
        if(s!=null)s.main.post(()->{
            if(s.running&&s.lostAt<0&&s.details&&s.connection!=null&&s.connection.samePeer(origin)&&
               Objects.equals(track,s.gate.track())&&Objects.equals(id,s.wantedCover)&&!Objects.equals(id,s.shownCover)){
                s.artTicket++;s.image=bitmap;s.shownCover=id;s.render("Управление плеером на ПК");
            }
        });
    }
    private static volatile String problem;
    static boolean enabled(){return enabled;}
    static String problem(){return problem;}
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService net=Executors.newSingleThreadExecutor(), covers=Executors.newSingleThreadExecutor();
    private final PcNoticeGate gate=new PcNoticeGate();
    private final NoticeSourceBinding binding=new NoticeSourceBinding();
    private final Runnable pollTask=this::poll, lossTask=this::expireLoss;
    private String run;
    private MediaSession media;
    private volatile Connection connection;
    private boolean running,polling,details,artFetching;
    private long lostAt=-1,coverRetryAt;
    private int networkTicket, artTicket;
    private String label,artist,wantedCover, shownCover,visualKey;
    private Bitmap image;
    private String playback="",sourceId;
    private PcNoticeTimeline timeline;
    private final PcNoticeTimeline.Pending pendingSeek=new PcNoticeTimeline.Pending();
    private String sending,metadataKey;
    private long transitionUntil,seekResumeAt,frozenPosition=-1;
    private boolean sessionActive;
    private volatile int commandEpoch;
    private int sessionGeneration;
    private long quickPollUntil,lastCommandRequested,lastApplied=-1,lastShared=-1;
    private boolean forcePoll;
    private void applyShared(Connection origin,JSONObject report,long requested,long sampled){
        Connection c=connection;
        if(!running||!activityForeground||c==null||!c.samePeer(origin)||gate.busy()||forcePoll||
           !NoticePollPolicy.valid(requested,lastCommandRequested,sampled,lastApplied))return;
        lastShared=sampled;networkTicket++;
        apply(report,sampled);
    }
    @Override public IBinder onBind(Intent intent){return null;}

    static boolean notificationsAllowed(Context context){
        NotificationManager m=context.getSystemService(NotificationManager.class);
        if(m==null||!m.areNotificationsEnabled())return false;
        NotificationChannel c=m.getNotificationChannel(CHANNEL);
        return c==null||c.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    static Intent start(Context context,boolean bluetooth,boolean details,String route){
        return new Intent(context,PcNoticeService.class).setAction(START)
            .putExtra("bluetooth",bluetooth).putExtra("details",details).putExtra("route",route);
    }
    static void stop(Context context){
        PcNoticeService old=current;
        if(old!=null)old.shutdown(null);
        else context.stopService(new Intent(context,PcNoticeService.class));
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String action=intent==null?null:intent.getAction();
        if(STOP.equals(action)){
            if(running&&Objects.equals(run,intent.getStringExtra("run")))shutdown(null);
            else if(!running)stopSelf();
            return START_NOT_STICKY;
        }
        if(ACTION.equals(action)){
            if(running&&Objects.equals(run,intent.getStringExtra("run")))fire(intent.getStringExtra("command"),intent.getIntExtra("revision",-1));
            else if(!running)stopSelf();
            return START_NOT_STICKY;
        }
        if(!START.equals(action)){if(!running)stopSelf();return START_NOT_STICKY;}
        if(running)return START_NOT_STICKY;
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Управление музыкой на ПК",NotificationManager.IMPORTANCE_LOW));
        manager.cancel(ALERT);
        boolean bluetooth=intent.getBooleanExtra("bluetooth",false);
        String expectedRoute=intent.getStringExtra("route");
        boolean btAccess=Build.VERSION.SDK_INT<31||checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;
        if(!PcNoticeGate.mayStart(START.equals(action),notificationsAllowed(this),bluetooth,btAccess)){
            shutdown("Разреши уведомления и доступ к выбранному соединению.");return START_NOT_STICKY;
        }
        details=intent.getBooleanExtra("details",false);run=UUID.randomUUID().toString();
        try{
            Notification initial=notification("Подключаюсь к ПК…",false);
            if(Build.VERSION.SDK_INT>=34)startForeground(NOTICE,initial,bluetooth?
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE:ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTICE,initial);
        }catch(RuntimeException e){shutdown("Android не разрешил запустить мини-плеер в фоне.");return START_NOT_STICKY;}
        running=true;enabled=true;problem=null;current=this;
        net.execute(()->{
            try{
                Vault.State paired=new Vault(this).list();
                Vault.Pc pc=paired.current(); Vault.Route route=pc==null?null:pc.active();
                Connection c=route!=null&&route.id.equals(expectedRoute)?route.connection:null;
                if(c==null||(c.bluetooth!=null)!=bluetooth)throw new IOException("Pair unavailable");
                main.post(()->{if(running){connection=c;schedule(0);}});
            }catch(Exception ignored){main.post(()->{if(running)shutdown("Сопряги телефон с ПК заново.");});}
        });
        return START_NOT_STICKY;
    }
    private PendingIntent open(){
        Intent i=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this,430,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private PendingIntent intent(String action,String command){
        Intent i=new Intent(this,PcNoticeService.class).setAction(action).putExtra("run",run)
            .putExtra("revision",gate.revision()).putExtra("command",command)
            .setData(Uri.parse("ruvemedia://pc-notice/"+run+"/"+(command==null?"stop":command+"/"+gate.revision())));
        return PendingIntent.getService(this,431,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private int noticeIcon(){
        int id=getResources().getIdentifier("ic_notice_pc","drawable",getPackageName());
        return id==0?android.R.drawable.ic_media_play:id;
    }
    private Notification.Builder base(String title,String message){
        return new Notification.Builder(this,CHANNEL).setSmallIcon(noticeIcon())
            .setContentTitle(title).setContentText(message).setContentIntent(open()).setOnlyAlertOnce(true).setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_TRANSPORT);
    }
    private Notification notification(String message,boolean mediaReady){
        Notification.Builder b=base(mediaReady&&details&&label!=null&&!label.isEmpty()?label:"Ruve Media · ПК",
            mediaReady&&details&&artist!=null&&!artist.isEmpty()?artist:message).setOngoing(true)
            .setPublicVersion(base("Ruve Media · ПК","Управление плеером").build());
        if(Build.VERSION.SDK_INT>=31)b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        int bits=gate.buttons();
        ArrayList<Integer> compact=new ArrayList<>(3);int index=0;
        if(mediaReady&&media!=null){
            if((bits&PcNoticeGate.PREVIOUS)!=0){compact.add(index++);b.addAction(android.R.drawable.ic_media_previous,"Предыдущий",intent(ACTION,"previous"));}
            if((bits&PcNoticeGate.PLAY)!=0){compact.add(index++);b.addAction(android.R.drawable.ic_media_play,"Воспроизвести",intent(ACTION,"play"));}
            if((bits&PcNoticeGate.PAUSE)!=0){compact.add(index++);b.addAction(android.R.drawable.ic_media_pause,"Пауза",intent(ACTION,"pause"));}
            if((bits&PcNoticeGate.NEXT)!=0){compact.add(index++);b.addAction(android.R.drawable.ic_media_next,"Следующий",intent(ACTION,"next"));}
            int[] indices=new int[compact.size()];
            for(int i=0;i<indices.length;i++)indices[i]=compact.get(i);
            Notification.MediaStyle style=new Notification.MediaStyle().setMediaSession(media.getSessionToken()).setShowActionsInCompactView(indices);
            b.setStyle(style);
            if(details&&image!=null)b.setLargeIcon(image);
        }
        b.addAction(android.R.drawable.ic_menu_close_clear_cancel,"Выключить мини-плеер",intent(STOP,null));
        b.setDeleteIntent(intent(STOP,null));
        return b.build();
    }
    private boolean trusted(MediaSession session){
        if(media!=session||!running||Build.VERSION.SDK_INT<28)return false;
        try{
            MediaSessionManager.RemoteUserInfo caller=session.getCurrentControllerInfo();
            if(caller==null)return false;
            if(caller.getUid()==1000)return true;
            String name=caller.getPackageName();
            if(!"com.android.systemui".equals(name))return false;
            ApplicationInfo info=getPackageManager().getApplicationInfo(name,0);
            return info.uid==caller.getUid()&&(info.flags&ApplicationInfo.FLAG_SYSTEM)!=0;
        }catch(Exception e){return false;}
    }
    private void session(){
        if(media!=null)return;
        sessionGeneration++;
        MediaSession session=new MediaSession(this,"RuveMediaPcNotice");
        media=session;
        session.setSessionActivity(open());
        session.setPlaybackToRemote(new VolumeProvider(VolumeProvider.VOLUME_CONTROL_FIXED,1,1){});
        session.setCallback(new MediaSession.Callback(){
            private void use(String action){if(trusted(session))fire(action,gate.revision());}
            @Override public void onPlay(){use("play");}
            @Override public void onPause(){use("pause");}
            @Override public void onSkipToPrevious(){use("previous");}
            @Override public void onSkipToNext(){use("next");}
            @Override public void onSeekTo(long position){if(trusted(session))seek(position); }
            @Override public void onCustomAction(String action,Bundle extras){
                if("ruve-stop".equals(action)&&trusted(session))shutdown(null);
            }
        },main);
        
    }
    private void release(){
        if(media!=null){media.setActive(false);media.release();media=null;}
        sessionActive=false;metadataKey=null;
    }
    private void render(String message){
        if(!running)return;
        boolean ready=gate.track()!=null;
        if(ready){
            session();
            if(!sessionActive){media.setActive(true);sessionActive=true;}
            long duration=timeline==null?-1:timeline.duration;
            String shownTitle=details&&label!=null&&!label.isEmpty()?label:"Ruve Media · ПК";
            String info=duration+"|"+shownTitle+"|"+(details?artist:"")+"|"+(details?shownCover:"");
            if(!info.equals(metadataKey)){
                metadataKey=info;
                MediaMetadata.Builder meta=new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,shownTitle);
                if(duration>0)meta.putLong(MediaMetadata.METADATA_KEY_DURATION,duration);
                if(details){
                    meta.putString(MediaMetadata.METADATA_KEY_ARTIST,artist);
                    if(image!=null)meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,image);
                }
                media.setMetadata(meta.build());
            }
            int bits=gate.buttons();
            long actions=0L;
            if((bits&PcNoticeGate.PREVIOUS)!=0)actions|=PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            if((bits&PcNoticeGate.NEXT)!=0)actions|=PlaybackState.ACTION_SKIP_TO_NEXT;
            if((bits&PcNoticeGate.PLAY)!=0)actions|=PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PLAY_PAUSE;
            if((bits&PcNoticeGate.PAUSE)!=0)actions|=PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_PLAY_PAUSE;
            if((bits&PcNoticeGate.SEEK)!=0&&timeline!=null&&timeline.seekable(SystemClock.elapsedRealtime()))actions|=PlaybackState.ACTION_SEEK_TO;
            int state="Playing".equals(playback)?PlaybackState.STATE_PLAYING:
                "Buffering".equals(playback)?PlaybackState.STATE_BUFFERING:"Paused".equals(playback)?PlaybackState.STATE_PAUSED:PlaybackState.STATE_STOPPED;
            media.setPlaybackState(new PlaybackState.Builder().setActions(actions).addCustomAction(
                new PlaybackState.CustomAction.Builder("ruve-stop","Выключить мини-плеер",android.R.drawable.ic_menu_close_clear_cancel).build()).setState(state,
                timeline==null?PlaybackState.PLAYBACK_POSITION_UNKNOWN:lostAt>=0?frozenPosition:timeline.position,
                timeline==null||lostAt>=0?0f:timeline.speed,lostAt>=0||timeline==null?SystemClock.elapsedRealtime():timeline.sampled).build());
        }else if(sessionActive){
            media.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_NONE,-1,0f).build());
            media.setMetadata(null);metadataKey=null;media.setActive(false);sessionActive=false;
        }
        String key=sessionGeneration+"|"+gate.revision()+"|"+ready+"|"+message+"|"+Objects.toString(label,"")+"|"+Objects.toString(artist,"")+"|"+shownCover;
        if(!key.equals(visualKey)){visualKey=key;getSystemService(NotificationManager.class).notify(NOTICE,notification(message,ready));}
    }
    private void schedule(long ms){
        main.removeCallbacks(pollTask);if(running)main.postDelayed(pollTask,ms);
    }
    private void poll(){
        Connection c=connection;
        if(!running||c==null||polling||gate.busy())return;
        if(!notificationsAllowed(this)||c.bluetooth!=null&&Build.VERSION.SDK_INT>=31&&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){shutdown(null);return;}
        if(NoticePollPolicy.useShared(activityForeground,lastShared,SystemClock.elapsedRealtime(),forcePoll)){schedule(500);return;}
        boolean forced=forcePoll;polling=true;int ticket=networkTicket;
        net.execute(()->{
            try{
                JSONObject s=c.state();
                final long sampled=SystemClock.elapsedRealtime();
                main.post(()->{
                    polling=false;if(!running)return;
                    if(ticket!=networkTicket){schedule(40);return;}
                    if(forced)forcePoll=false;
                    apply(s,sampled);
                });
            }catch(Exception e){main.post(()->{
                polling=false;if(running){if(ticket==networkTicket)failure(e);else schedule(30);}
            });}
        });
    }
    private void apply(JSONObject state,long sampled){
        if(sampled<lastApplied){schedule(100);return;}
        lastApplied=sampled;
        if(lostAt>=0){lostAt=-1;main.removeCallbacks(lossTask);gate.settle();gate.invalidate();}
        String track=state.optString("track","");
        playback=state.optString("playback","");
        String snapshotSource=state.optString("sourceId",null);
        boolean sourceValid=PhoneMediaShare.isSourceId(snapshotSource);
        if(!sourceValid)snapshotSource=null;
        if(!PairCode.PIN.matcher(track).matches()||"Unavailable".equals(playback)||
           (state.optJSONArray("sources")!=null&&!sourceValid))track=null;
        int bits=PcNoticeGate.controls(playback,state.optBoolean("canPrevious"),state.optBoolean("canNext"),
            state.optBoolean("canPlay"),state.optBoolean("canPause"));
        long now=SystemClock.elapsedRealtime();
        if(NoticeRecovery.holdTrack(now,transitionUntil,gate.track(),track,playback,bits)){
            forcePoll=true;render("Переключение трека…");schedule(300);return;
        }
        boolean replacement=binding.confirm(track!=null,snapshotSource);
        if(replacement){
            commandEpoch++;networkTicket++;gate.invalidate();pendingSeek.clear();release();
        }
        boolean changed=!Objects.equals(gate.track(),track)||!Objects.equals(sourceId,snapshotSource);
        if(!Objects.equals(sourceId,snapshotSource))gate.invalidate();
        sourceId=snapshotSource;
        if(changed){pendingSeek.clear();seekResumeAt=now+650;}
        transitionUntil=0;forcePoll=false;gate.settle();
        timeline=track==null?null:new PcNoticeTimeline(playback,state.optLong("positionMs",-1),
            state.optLong("durationMs",-1),state.optDouble("rate",1),state.optLong("seekMinMs",-1),state.optLong("seekMaxMs",-1),sampled);
        if(timeline!=null&&timeline.seekable(now))bits|=PcNoticeGate.SEEK;
        gate.install(track,bits);
        label=publicText(state.optString("title",""));artist=publicText(state.optString("artist",""));
        String expected=details&&track!=null?state.optString("artworkId",""):null;
        if(expected!=null&&!PairCode.PIN.matcher(expected).matches())expected=null;
        if(!Objects.equals(wantedCover,expected)){
            wantedCover=expected;image=null;shownCover=null;coverRetryAt=0;artTicket++;
        }
        render(track==null?"На ПК нет активного трека":"Управление плеером на ПК");
        if(expected!=null&&!expected.equals(shownCover)&&!artFetching&&SystemClock.elapsedRealtime()>=coverRetryAt&&
            !NoticePollPolicy.useShared(activityForeground,lastShared,SystemClock.elapsedRealtime(),false))art(expected,track);
        Long queued=pendingSeek.take(track);
        if(queued!=null&&timeline!=null&&timeline.limit(queued,now)!=null){seek(queued);return;}
        schedule(track==null?2200:now<quickPollUntil?450:connection.bluetooth==null?1400:1900);
    }
    private static String publicText(String value){
        if(value==null)return "";
        return value.substring(0,Math.min(160,value.length()));
    }
    private void art(String id,String track){
        Connection c=connection;int ticket=artTicket;
        artFetching=true;
        covers.execute(()->{
            Bitmap photo=null;
            try{
                byte[] bytes=c.art(id);BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
                if(o.outWidth>0&&o.outHeight>0&&o.outWidth<=320&&o.outHeight<=320){o.inJustDecodeBounds=false;photo=BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);}
            }catch(Exception ignored){}
            final Bitmap received=photo;
            main.post(()->{
                artFetching=false;
                if(!running||lostAt>=0||ticket!=artTicket||!Objects.equals(id,wantedCover)||!Objects.equals(track,gate.track())){
                    if(received!=null)received.recycle();return;
                }
                if(received!=null){image=received;shownCover=id;render("Управление плеером на ПК");}
                else coverRetryAt=SystemClock.elapsedRealtime()+8000;
            });
        });
    }
    private void seek(long requested){
        if(!running||lostAt>=0||forcePoll||transitionUntil>0||SystemClock.elapsedRealtime()<seekResumeAt||timeline==null||gate.track()==null)return;
        Integer bounded=timeline.limit(requested,SystemClock.elapsedRealtime());
        if(bounded==null)return;
        if(gate.busy()){
            if("seek".equals(sending))pendingSeek.offer(gate.track(),requested);
            return;
        }
        fire("seek",bounded,gate.revision());
    }
    private void fire(String action,int revision){fire(action,null,revision);}
    private void fire(String action,Integer value,int revision){
        Connection c=connection;String track=gate.track();
        if(!running||c==null||lostAt>=0||forcePoll||transitionUntil>0||
           "seek".equals(action)&&(value==null||SystemClock.elapsedRealtime()<seekResumeAt)||!gate.begin(action,revision))return;
        if("previous".equals(action)||"next".equals(action)){
            pendingSeek.clear();transitionUntil=SystemClock.elapsedRealtime()+LOSS_LIMIT;
        }
        int epoch=commandEpoch;String targetSource=sourceId;
        sending=action;lastCommandRequested=SystemClock.elapsedRealtime();
        networkTicket++;render("Отправляю команду на ПК…");
        net.execute(()->{
            Exception failure=null;
            try{if(connection==c&&epoch==commandEpoch)c.action(action,value,track,targetSource);}
            catch(Exception e){failure=e;}
            final Exception error=failure;
            main.post(()->{
                if(!running||epoch!=commandEpoch)return;
                sending=null;gate.settle();
                if(error==null){lastCommandRequested=SystemClock.elapsedRealtime();forcePoll=true;if("seek".equals(action))quickPollUntil=SystemClock.elapsedRealtime()+1150;schedule(0);return;}
                pendingSeek.clear();
                if(error instanceof Connection.Response&&((Connection.Response)error).status==409){
                    transitionUntil=0;forcePoll=true;lastCommandRequested=SystemClock.elapsedRealtime();render("Действие стало недоступно");schedule(0);return;
                }
                failure(error);
            });
        });
    }
    private boolean permanent(Exception error){
        Throwable e=error;
        for(int i=0;e!=null&&i<8;i++,e=e.getCause()){
            if(e instanceof javax.net.ssl.SSLException||e instanceof java.security.cert.CertificateException)return true;
            if(e instanceof Connection.Response){
                int code=((Connection.Response)e).status;
                if(code==401||code==403)return true;
            }
        }
        return false;
    }
    private void failure(Exception e){
        if(permanent(e)){shutdown("Защищённая связь или сопряжение с ПК недействительны. Открой Ruve Media.");return;}
        long now=SystemClock.elapsedRealtime();
        if(lostAt<0){
            lostAt=now;commandEpoch++;gate.invalidate();frozenPosition=timeline==null?-1:NoticeRecovery.freeze(timeline,now);
            main.postDelayed(lossTask,LOSS_LIMIT);
        }
        gate.settle();pendingSeek.clear();sending=null;lastShared=-1;forcePoll=true;transitionUntil=0;artTicket++;
        if(NoticeRecovery.expired(now,lostAt))expireLoss();
        else render("Нет связи с ПК · переподключение…");
        schedule(NoticeRecovery.expired(now,lostAt)?5000:connection.bluetooth==null?1200:1700);
    }
    private void expireLoss(){
        if(!running||lostAt<0||!NoticeRecovery.expired(SystemClock.elapsedRealtime(),lostAt))return;
        gate.complete();sourceId=null;timeline=null;playback="";wantedCover=null;shownCover=null;image=null;label=null;artist=null;artTicket++;
        render("Ждём подключения к ПК · плеер скрыт");
    }
    private void shutdown(String reason){
        running=false;enabled=false;problem=reason;connection=null;commandEpoch++;
        main.removeCallbacks(pollTask);main.removeCallbacks(lossTask);gate.complete();release();stopForeground(STOP_FOREGROUND_REMOVE);
        if(reason!=null&&notificationsAllowed(this)){
            NotificationManager m=getSystemService(NotificationManager.class);
            m.notify(ALERT,base("Мини-плеер ПК выключен",reason).setStyle(new Notification.BigTextStyle().bigText(reason)).setAutoCancel(true).build());
        }
        stopSelf();
    }
    @Override public void onDestroy(){
        running=false;enabled=false;connection=null;
        if(current==this)current=null;
        main.removeCallbacksAndMessages(null);release();stopForeground(STOP_FOREGROUND_REMOVE);net.shutdownNow();covers.shutdownNow();
        super.onDestroy();
    }
}
