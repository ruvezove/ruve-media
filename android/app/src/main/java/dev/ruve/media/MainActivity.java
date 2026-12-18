package dev.ruve.media;

import android.app.*;
import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import android.content.res.ColorStateList;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;

public final class MainActivity extends androidx.activity.ComponentActivity {
    private static final int CAMERA_PERMISSION=21,SCAN_QR=22,IMAGE_QR=23,BLUETOOTH_PERMISSION=24,NOTICE_PERMISSION=25;
    private PairCode pendingBluetooth;
    private static final int BG=RuveTheme.BLACK,CARD=RuveTheme.CARD,TEXT=RuveTheme.TEXT,MUTED=RuveTheme.MUTED;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final ExecutorService artworkIo=Executors.newSingleThreadExecutor();
    private final ExecutorService thumbnailIo=Executors.newSingleThreadExecutor();
    private final java.util.ArrayList<Future<?>> thumbnailTasks=new java.util.ArrayList<>();
    private Vault vault;
    private Vault.State profiles=new Vault.State();
    private UiSink compose;
    private SftpBrowser sftp;
    private PcMonitor monitor;
    private FindPhoneRemote findPhone;
    private ContactsShare contactsShare;
    private PhoneNoticeRemote phoneNotices;
    private boolean resumed;
    private PresentationRemote presentation;
    private PeerTransfer transfer;
    private YasbRemote yasb;
    private boolean presentationOpen;
    private boolean adding,historyDisplayed,sourceBusy;
    private boolean profileProofAttempted,profilesReadable=true;
    private String noticeRoute,noticeStamp;
    private long routeGeneration;
    private final Map<String,Bitmap> composeThumbs=new LinkedHashMap<>();
    private final Map<String,String> composeThumbIds=new LinkedHashMap<>();
    private final Map<String,String> bluetoothOptions=new LinkedHashMap<>();
    private JSONArray btChoices=new JSONArray();
    private PairCode btPairTarget;
    private JSONObject reported;
    private String sourceId;
    private int thumbsEpoch;
    private WallpaperLayer wallpaper;
    private boolean wallEnabled;
    private volatile Connection connection;
    private volatile boolean active;
    private boolean destroyed,polling,pairing,dragging,muted;
    private volatile boolean sharePhone;
    private final NetworkHold networkHold=new NetworkHold();
    private PhoneMediaShare phoneShare;
    private TextView networkWarning,displayHint;
    private boolean displayRejected,displayPending,displaySupported=true;
    private Button phoneShareButton;
    private boolean noticeDetails,noticePermissionInFlight;
    private int clearedNetworkTicket=-1;
    private String shownArtwork,wantedArtwork,lastArtworkFailure,sourceIdentity;
    private final CoverTransition coverTransition=new CoverTransition();
    private final SkipPosition skipPosition=new SkipPosition();
    private long lastArtworkFailureAt;
    private int artGeneration;
    private boolean requestingArt;
    private final CoverHistory history=new CoverHistory();
    private MusicSurface musicSurface;
    private int swapDirection,coverKind=-1;
    private String swapTrack;
    private SeekBar timeline;
    private TextView clocks,totalClock;
    private String track,dragTrack,playTarget;
    private int position,duration,seekMin,seekMax;
    private double rate;
    private long sampled;
    private boolean seeking,hasClock,commandPending,muteKnown,guardedSkip;
    private final Runnable clockTick=new Runnable(){public void run(){
        if(active){updateTimeline();publish();ui.postDelayed(this,250);}
    }};
    private TextView status,title,artist,volumeText;
    private EditText label;
    private PairCode selectedPair;
    private Button pairConfirm;
    private TextView seekHint;
    private int clockSecond=Integer.MIN_VALUE,totalSecond=Integer.MIN_VALUE;
    private Bitmap visibleCover;
    private SeekBar volume;
    private Button mute,display;
    private TransportButton playPause,previous,next,stop;
    private int mutationSerial,volumeSerial;
    private Integer queuedVolume;
    private boolean writingVolume;
    private int confirmedVolume=-1;
    private boolean usedVolumeUp,usedVolumeDown;
    private String seekTrack;
    private int seekTarget;
    private long seekUntil,seekAt;
    private final class TransportButton extends Button {
        TransportButton(String name,boolean primary){super(MainActivity.this);}
        void icon(String value){}
    }
    private final Runnable pollTick=()->poll();

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        vault=new Vault(this);
        phoneShare=new PhoneMediaShare(this);
        build();
        presentation=new PresentationRemote(this::publish);
        transfer=new PeerTransfer(this,this::publish);
        sftp=new SftpBrowser(this,this::publish);
        monitor=new PcMonitor(this::publish);
        findPhone=new FindPhoneRemote(this,this::publish);
        contactsShare=new ContactsShare(this,this::publish);
        phoneNotices=new PhoneNoticeRemote(this,this::publish);
        yasb=new YasbRemote(this::publish);
        try{
            profiles=vault.list();
            connection=profiles.connection();
            wallEnabled=profiles.current()!=null&&profiles.current().wallpaper;
        }catch(Exception ex){profilesReadable=false;writeText(status,"Сохранённые подключения не удалось открыть. Не удаляю их автоматически.");}
        showPanels();
        compose=RuveCompose.install(this,this::dispatch);
        publish();
    }
    @Override protected void onStart(){super.onStart();active=true;PcNoticeService.foreground(true);refreshPresentation();refreshTransfer();refreshYasb();if(networkHold.lost())clearAfterGrace(networkHold.ticket());schedule(40);ui.post(clockTick);}
    @Override protected void onResume(){super.onResume();resumed=true;publish();}
    @Override protected void onPause(){resumed=false;findPhone.pause();contactsShare.pause();phoneNotices.configure(connection,routeStamp(),false);super.onPause();}
    @Override protected void onStop(){active=false;PcNoticeService.foreground(false);presentation.hide();transfer.pause();sftp.pause();monitor.pause();yasb.stop();wallpaper.clear();usedVolumeUp=false;usedVolumeDown=false;ui.removeCallbacks(pollTick);ui.removeCallbacks(clockTick);super.onStop();}
    @Override protected void onDestroy(){destroyed=true;presentation.close();transfer.close();sftp.destroy();monitor.close();findPhone.close();contactsShare.close();phoneNotices.close();yasb.close();wallpaper.close();closeRecent();ui.removeCallbacksAndMessages(null);io.shutdownNow();artworkIo.shutdownNow();thumbnailIo.shutdownNow();super.onDestroy();}
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(contactsShare!=null){
            if(!focused)contactsShare.pause();
            publish();
        }
    }
    private void onUi(Runnable r){ui.post(()->{if(!destroyed){r.run();publish();}});}
    private void writeText(TextView target,CharSequence value){
        if(!android.text.TextUtils.equals(target.getText(),value))target.setText(value);
    }
    private void build(){
        // Transient Android widget fields act only as adapters for existing media-state logic.
        // The sole attached UI is RuveCompose.install below; this creates no layout or dialogs.
        Window window=getWindow();
        window.setStatusBarColor(android.graphics.Color.TRANSPARENT);
        window.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT>=30)window.setDecorFitsSystemWindows(false);
        status=new TextView(this);status.setText("ПК не подключён");
        title=new TextView(this);title.setText("Ожидаю медиаданные");
        artist=new TextView(this);volumeText=new TextView(this);
        networkWarning=new TextView(this);networkWarning.setVisibility(View.GONE);
        label=new EditText(this);label.setText("Мой Android");
        pairConfirm=new Button(this);pairConfirm.setVisibility(View.GONE);
        display=new Button(this);display.setEnabled(false);displayHint=new TextView(this);
        phoneShareButton=new Button(this);previous=new TransportButton("previous",false);
        next=new TransportButton("next",false);stop=new TransportButton("stop",false);playPause=new TransportButton("play",true);
        mute=new Button(this);volume=new SeekBar(this);volume.setMax(100);
        timeline=new SeekBar(this);clocks=new TextView(this);totalClock=new TextView(this);seekHint=new TextView(this);
        musicSurface=new MusicSurface(this);wallpaper=new WallpaperLayer(musicSurface);
    }
    private void showDisplay(boolean online){
        DisplayAction.State state=DisplayAction.state(online,networkHold.lost(),displaySupported&&!displayRejected,displayPending);
        display.setEnabled(state==DisplayAction.State.READY);
        String hint;
        switch(state){
            case CHECKING:hint="Проверяю подключение к ПК…";break;
            case OFFLINE:hint="Нет связи с ПК";break;
            case UNAVAILABLE:hint=displayRejected?"ПК не смог погасить дисплей. Переподключись и попробуй снова.":
                "Мост на ПК не поддерживает отключение дисплея.";break;
            case PENDING:hint="Отправляю команду на ПК…";break;
            default:hint="Только экран: компьютер и приложения продолжат работать.";
        }
        writeText(displayHint,hint);
    }
    private void updatePhoneShareButton(){
        writeText(phoneShareButton,sharePhone?"Управлять телефоном с ПК · включено":"Управлять телефоном с ПК · выключено");
        phoneShareButton.setSelected(sharePhone);
        phoneShareButton.setEnabled(!networkHold.lost()||sharePhone);
        phoneShareButton.setContentDescription(sharePhone?"Отключить управление медиа телефона с ПК":"Включить управление медиа телефона с ПК");
    }
    private void share(boolean enable){
        Connection c=connection;
        if(!enable){
            sharePhone=false;phoneShare.clear();updatePhoneShareButton();
            if(c!=null)io.execute(()->{try{if(connection==c)c.phoneState(null,false);}catch(Exception ignored){}});return;
        }
        if(networkHold.lost()||c==null)return;
        if(phoneShare.allowed()){sharePhone=true;updatePhoneShareButton();schedule(0);}
        else try{startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));}
        catch(android.content.ActivityNotFoundException ignored){writeText(status,"Открой доступ к уведомлениям в настройках Android.");}
    }
    private void networkRecovered(){
        if(!networkHold.lost())return;
        networkHold.recover();displayRejected=false;networkWarning.setVisibility(View.GONE);updatePhoneShareButton();
    }
    private boolean unsafeConnection(Exception error){
        for(Throwable e=error;e!=null;e=e.getCause()){
            if(e instanceof javax.net.ssl.SSLException||e instanceof java.security.cert.CertificateException)return true;
            if(e instanceof Connection.Response){
                int code=((Connection.Response)e).status;
                if(code==401||code==403)return true;
            }
            if(e.getCause()==e)break;
        }
        return false;
    }
    private boolean transportFailure(Exception e){
        return unsafeConnection(e)||e instanceof IOException&&!(e instanceof Connection.Response);
    }
    private void networkFailed(Exception e){
        boolean security=unsafeConnection(e);
        long now=SystemClock.elapsedRealtime();
        boolean first=!networkHold.lost();
        int ticket=networkHold.fail(now,security);
        updatePhoneShareButton();showDisplay(false);refreshPresentation();
        if(first||security){
            writeText(status,"Нет связи с ПК");
            writeText(networkWarning,security?failure(e):"Нет связи с ПК. Переподключаюсь…");
            networkWarning.setVisibility(View.VISIBLE);
        }
        if(first){
            queuedVolume=null;dragging=false;seeking=false;dragTrack=null;
            playPause.setEnabled(false);previous.setEnabled(false);next.setEnabled(false);
            stop.setEnabled(false);timeline.setEnabled(false);volume.setEnabled(false);mute.setEnabled(false);
            clearSeek();skipPosition.clear();sourceBusy=false;
        }
        if(security){PcNoticeService.stop(this);wallpaper.clear();}
        if(security||networkHold.expire(ticket,now))clearAfterGrace(ticket);
        else if(first)ui.postDelayed(()->clearAfterGrace(ticket),networkHold.delay(now));
        schedule(security?2800:950);
    }
    private void clearAfterGrace(int ticket){
        long now=SystemClock.elapsedRealtime();
        if(!networkHold.lost()||networkHold.ticket()!=ticket||clearedNetworkTicket==ticket)return;
        if(!networkHold.expire(ticket,now)){ui.postDelayed(()->clearAfterGrace(ticket),networkHold.delay(now));return;}
        clearedNetworkTicket=ticket;wallpaper.clear();
        controls(false,false);resetArtwork(false);writeText(title,"Нет связи с ПК");writeText(artist,"");
        timeline.setProgress(0);clearClockText("—","");seekHint.setVisibility(View.GONE);
        volume.setProgress(0);
    }
    private String routeId(){
        Vault.Pc pc=profiles.current();Vault.Route route=pc==null?null:pc.active();
        return route==null?"":route.id;
    }
    private String routeStamp(){return routeId()+":"+routeGeneration;}
    private String seekKey(){return routeStamp()+":"+Objects.toString(track,"")+":"+Objects.toString(sourceId,"");}
    private boolean saveProfiles(){
        try{vault.save(profiles);return true;}
        catch(Exception e){writeText(status,"Не удалось сохранить настройки подключений.");return false;}
    }
    private void rememberAddress(Connection peer){
        if(peer.bluetooth!=null||connection!=peer)return;
        Vault.Pc pc=profiles.current();if(pc==null||Objects.equals(pc.lastIp,peer.host))return;
        String old=pc.lastIp;pc.lastIp=peer.host;if(!saveProfiles())pc.lastIp=old;
    }
    private void rememberIdentity(Connection peer,JSONObject state){
        Vault.Pc pc=profiles.current();if(pc==null||pc.identity!=null||connection!=peer)return;
        String proof=PcIdentity.verified(state,peer.pin);if(proof==null)return;
        pc.identity=proof;
        // An existing legacy profile may acquire its verified identity after an upgrade.
        Vault.Pc matched=null;
        for(Vault.Pc other:profiles.pcs)if(other!=pc&&proof.equals(other.identity)&&pc.routes.size()+other.routes.size()<=6){matched=other;break;}
        if(matched!=null){pc.routes.addAll(matched.routes);profiles.pcs.remove(matched);}
        if(!saveProfiles()){
            if(matched!=null){pc.routes.removeAll(matched.routes);profiles.pcs.add(matched);}
            pc.identity=null;
        }
    }
    private void activateProfile(){
        PcNoticeService.stop(this);
        sharePhone=false;phoneShare.clear();updatePhoneShareButton();
        presentation.hide();wallpaper.clear();closeRecent();networkHold.recover();networkWarning.setVisibility(View.GONE);
        Connection saved=profiles.connection();routeGeneration++;
        try{connection=saved==null?null:Connection.fromSaved(saved.saved());}
        catch(Exception e){connection=null;writeText(status,"Не удалось открыть выбранный способ связи.");}
        profileProofAttempted=false;
        wallEnabled=profiles.current()!=null&&profiles.current().wallpaper;
        adding=false;clearPairPreview();reported=null;sourceId=null;sourceBusy=false;
        displayPending=false;displayRejected=false;displaySupported=true;
        mutationSerial++;volumeSerial++;commandPending=false;queuedVolume=null;writingVolume=false;dragging=false;seeking=false;dragTrack=null;
        clearSeek();resetArtwork(true);controls(false,false);
        writeText(title,"Ожидаю медиаданные");writeText(artist,"");
        showPanels();schedule(0);
    }
    private void selectPc(String id){
        if(pairing||!profilesReadable)return;
        for(Vault.Pc pc:profiles.pcs)if(pc.id.equals(id)){
            if(id.equals(profiles.selected)){adding=false;clearPairPreview();return;}
            String old=profiles.selected;profiles.selected=id;
            if(saveProfiles())activateProfile();else profiles.selected=old;
            return;
        }
    }
    private void selectRoute(String id){
        if(pairing||!profilesReadable)return;
        for(Vault.Pc pc:profiles.pcs)for(Vault.Route route:pc.routes)if(route.id.equals(id)){
            if(id.equals(routeId())){adding=false;clearPairPreview();return;}
            String old=profiles.selected,previousRoute=pc.route;
            profiles.selected=pc.id;pc.route=id;
            if(saveProfiles())activateProfile();else{profiles.selected=old;pc.route=previousRoute;}
            return;
        }
    }
    private void selectSource(String id){
        Connection c=connection;
        if(c==null||sourceBusy||networkHold.lost()||reported==null||!reported.has("sources"))return;
        if(id!=null){
            JSONArray choices=reported.optJSONArray("sources");
            boolean found=false;
            if(choices!=null)for(int i=0;i<choices.length();i++){
                JSONObject item=choices.optJSONObject(i);
                if(item!=null&&id.equals(item.optString("id"))){found=true;break;}
            }
            if(!found)return;
        }
        sourceBusy=true;mutationSerial++;clearSeek();skipPosition.clear();
        timeline.setEnabled(false);previous.setEnabled(false);next.setEnabled(false);stop.setEnabled(false);playPause.setEnabled(false);
        io.execute(()->{
            try{if(connection==c&&active)c.selectSource(id);}
            catch(Exception e){onUi(()->{if(connection==c){sourceBusy=false;writeText(status,failure(e));}});}
            finally{onUi(()->{if(connection==c)schedule(0);});}
        });
    }
    private void dispatch(String name,String value){
        if(destroyed||name==null)return;
        if(value==null)value="";
        try{
            boolean current=track!=null&&seekKey().equals(value)&&!sourceBusy;
            switch(name){
                case "qr": if(profilesReadable&&(connection==null||adding))startScan();break;
                case "file": if(profilesReadable&&(connection==null||adding))openImage();break;
                case "manual": if(profilesReadable&&(connection==null||adding))manualEntry(value);break;
                case "rm1": if(profilesReadable&&(connection==null||adding))acceptCode(value);break;
                case "pair":
                    if(profilesReadable&&(connection==null||adding)&&selectedPair!=null){
                        label.setText(value);pair();
                    }
                    break;
                case "bt":
                    PairCode target=btPairTarget;String mac=bluetoothOptions.get(value);
                    if(target!=null&&mac!=null&&(connection==null||adding)){
                        btChoices=new JSONArray();btPairTarget=null;bluetoothOptions.clear();pair(target,mac);
                    }
                    break;
                case "bt-permission":
                    if(!bluetoothAllowed())requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},BLUETOOTH_PERMISSION);
                    break;
                case "pc-add":
                    if(!pairing&&profilesReadable){adding=true;clearPairPreview();writeText(status,"Добавление компьютера или способа связи.");}
                    break;
                case "pc-cancel":
                    if(!pairing){adding=false;clearPairPreview();if(connection!=null)writeText(status,"Подключение · "+connection.routeName());}
                    break;
                case "yasb-open": yasb.open(true);refreshYasb();break;
                case "sms-compose": {
                    if(!active||!hasWindowFocus())break;
                    JSONObject message; try{message=new JSONObject(value);}catch(org.json.JSONException invalid){break;}
                    var draft=LocalSmsDraft.create(message.optString("phone"),message.optString("text"));
                    if(draft==null){Toast.makeText(this,"Проверь номер и текст.",Toast.LENGTH_SHORT).show();break;}
                    try{startActivity(new Intent(Intent.ACTION_SENDTO,android.net.Uri.fromParts("smsto",draft.phone(),null)).putExtra("sms_body",draft.text()));}
                    catch(android.content.ActivityNotFoundException | SecurityException e){
                        Toast.makeText(this,"Android не нашёл приложение для SMS.",Toast.LENGTH_SHORT).show();
                    }
                    break;
                }
                case "contacts-open": contactsShare.open(true);break;
                case "contacts-close": contactsShare.open(false);break;
                case "contacts-share", "contacts-stop": contactsShare.command(name,value);break;
                case "notices-open": phoneNotices.open(true);break;
                case "notices-close": phoneNotices.open(false);break;
                case "notices-toggle-app", "notices-enable", "notices-disable": phoneNotices.command(name,value);break;
                case "notices-permission": {
                    if (!active || !resumed || !hasWindowFocus() || android.os.Build.VERSION.SDK_INT<27 || !phoneNotices.permissionUi()) break;
                    var settings=new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                    if (android.os.Build.VERSION.SDK_INT>=30) {
                        var detail=new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                new android.content.ComponentName(this,PhoneNoticePermission.class).flattenToString());
                        try { startActivity(detail); break; }
                        catch(android.content.ActivityNotFoundException absent) { /* Fall back to Android listener settings. */ }
                    }
                    try{startActivity(settings);}catch(android.content.ActivityNotFoundException e){
                        Toast.makeText(this,"Системный экран доступа недоступен.",Toast.LENGTH_SHORT).show();
                    }
                    break;
                }
                case "findphone-enable", "findphone-disable", "findphone-stop": findPhone.command(name,value);break;
                case "monitor-open": monitor.open(true);break;
                case "monitor-close": monitor.open(false);break;
                case "sftp-open", "sftp-close", "sftp-request", "sftp-connect", "sftp-list", "sftp-download", "sftp-disconnect", "sftp-revoke", "sftp-refresh":
                    sftp.act(name,value);break;
                case "yasb-close": yasb.open(false);refreshYasb();break;
                case "yasb-set": yasb.set(value);break;
                case "clipboard-open", "clipboard-close", "clipboard-read-local", "clipboard-send", "clipboard-request",
                     "clipboard-apply", "clipboard-clear", "files-open", "files-close", "file-pick", "file-save", "file-cancel":
                    transfer.command(name,value);break;
                case "presentation-open": presentationOpen=true;refreshPresentation();break;
                case "presentation-close": presentationOpen=false;presentation.hide();break;
                case "presentation-previous": if(presentationOpen&&active)presentation.command("previous",value);break;
                case "presentation-next": if(presentationOpen&&active)presentation.command("next",value);break;
                case "pc-switch": selectPc(value);break;
                case "pc-route": selectRoute(value);break;
                case "forget-pc":
                    if(value.startsWith(routeStamp()+"|"))forgetPc(value.substring(routeStamp().length()+1));
                    break;
                case "display": if(active&&routeStamp().equals(value)&&display.isEnabled())command("display-off",null);break;
                case "share-on": share(true);break;
                case "share-off": share(false);break;
                case "notice-start": requestNotice("details".equals(value));break;
                case "notice-stop": PcNoticeService.stop(this);break;
                case "wallpaper": if(connection!=null)setWallpaper("1".equals(value));break;
                case "history-open": historyDisplayed=true;loadComposeThumbnails();break;
                case "history-close": closeRecent();break;
                case "prev": if(current&&active&&previous.isEnabled())skip("previous");break;
                case "next": if(current&&active&&next.isEnabled())skip("next");break;
                case "toggle": if(current&&playPause.isEnabled()&&playTarget!=null)command(playTarget,null,track);break;
                case "stop": if(current&&stop.isEnabled())command("stop",null,track);break;
                case "seek":
                    int sep=value.lastIndexOf('|');
                    if(!sourceBusy&&canSeek()&&sep>0&&seekKey().equals(value.substring(0,sep)))sendSeek(Integer.parseInt(value.substring(sep+1)),track);
                    break;
                case "volume":
                    if(volume.isEnabled()&&value.startsWith(routeStamp()+"|"))setVolume(Integer.parseInt(value.substring(routeStamp().length()+1)));
                    break;
                case "mute": if(routeStamp().equals(value)&&mute.isEnabled()&&muteKnown)command("mute",muted?0:1);break;
                case "source": selectSource(value.isEmpty()?null:value);break;
                case "shuffle":
                    if(value.startsWith(seekKey()+"|")&&!sourceBusy&&sourceId!=null&&track!=null&&reported!=null&&reported.optBoolean("canShuffle")&&!reported.isNull("shuffle")){
                        int mode=Integer.parseInt(value.substring(seekKey().length()+1));if(mode==0||mode==1)command("shuffle",mode,track);
                    }
                    break;
                case "repeat":
                    if(value.startsWith(seekKey()+"|")&&!sourceBusy&&sourceId!=null&&track!=null&&reported!=null&&reported.optBoolean("canRepeat")&&!reported.isNull("repeat")){
                        int mode=Integer.parseInt(value.substring(seekKey().length()+1));if(mode>=0&&mode<=2)command("repeat",mode,track);
                    }
                    break;
            }
        }catch(NumberFormatException ignored){}
        publish();
    }
    private void refreshYasb(){
        yasb.configure(connection,routeStamp(),active&&!networkHold.lost());
    }
    private void refreshTransfer(){
        transfer.configure(connection,routeStamp(),active&&!networkHold.lost(),reported);
    }
    private void refreshPresentation(){
        if(!presentationOpen||!active){presentation.hide();return;}
        String availability;
        if(connection==null)availability="unpaired";
        else if(networkHold.lost())availability="offline";
        else if(reported==null)availability="checking";
        else if(!reported.optBoolean("presentationSupported"))availability="old";
        else if(!reported.optBoolean("presentationEnabled"))availability="disabled";
        else availability="enabled";
        presentation.show(connection,availability);
    }
    private String wallpaperHint(){
        if(connection==null||reported==null||networkHold.lost())return "Фон появится после подключения к ПК.";
        if(!reported.has("wallpaperAvailable"))return "Этот Windows-мост не передаёт обои. Обнови Ruve Media на ПК до 0.1.17 или новее.";
        if(!wallEnabled)return "Размытый фон из обоев можно включить здесь. Он виден только в плеере.";
        if(!reported.optBoolean("wallpaperAvailable"))return "В трее Ruve Media на ПК включи «Поделиться обоями ПК с телефоном».";
        switch(wallpaper.status()){
            case "missing":return "ПК не предоставил изображение. Проверь, что на главном мониторе выбраны локальные обои.";
            case "error":return "Не удалось загрузить обои с ПК. Пока используется запасной фон.";
            case "ready":return "Обои получены. Они не сохраняются на телефоне и не показываются в шторке.";
            default:return "Загружаю обои с ПК…";
        }
    }
    private void publish(){
        if(compose==null||destroyed)return;
        try{
            JSONObject s=new JSONObject();
            sftp.configure(connection,routeStamp(),profiles.selected,active&&!networkHold.lost());
            sftp.state(s);
            monitor.configure(connection,routeStamp(),active&&!networkHold.lost());
            monitor.state(s);
            findPhone.configure(connection,profiles.selected,routeStamp(),active&&resumed&&!networkHold.lost());
            findPhone.state(s);
            contactsShare.configure(connection,routeStamp(),active&&resumed&&hasWindowFocus()&&!networkHold.lost());
            contactsShare.state(s);
            phoneNotices.configure(connection,routeStamp(),active&&resumed&&hasWindowFocus()&&!networkHold.lost());
            phoneNotices.state(s);
            JSONArray pcs=new JSONArray(),recent=new JSONArray();
            for(Vault.Pc pc:profiles.pcs){
                JSONArray routes=new JSONArray();
                for(Vault.Route r:pc.routes)routes.put(new JSONObject().put("id",r.id).put("label",r.label()).put("active",r.id.equals(routeId())));
                Vault.Route chosen=pc.active();
                Connection selected=chosen==null?null:chosen.connection;
                String mode=selected!=null&&selected.bluetooth!=null?"Bluetooth":
                    selected!=null&&PairCode.isTailnet(selected.host)?"Tailscale":"Local";
                String ip=pc.lastIp;
                if(ip==null&&selected!=null&&selected.bluetooth==null)ip=selected.host;
                if(ip==null)for(Vault.Route alternate:pc.routes)if(alternate.connection.bluetooth==null){ip=alternate.connection.host;break;}
                pcs.put(new JSONObject().put("id",pc.id).put("label",pc.label).put("route",chosen==null?"":chosen.label())
                    .put("mode",mode).put("ip",ip).put("active",pc.id.equals(profiles.selected)).put("routes",routes));
            }
            if(historyDisplayed){
                for(CoverHistory.Entry e:history.recent())recent.put(new JSONObject().put("id",e.track).put("title",e.title));
                loadComposeThumbnails();
            }
            boolean offline=networkHold.lost();
            s.put("paired",connection!=null).put("adding",adding).put("status",status.getText().toString())
                .put("offline",networkWarning.getVisibility()==View.VISIBLE?networkWarning.getText().toString():"")
                .put("title",title.getText().toString()).put("artist",artist.getText().toString())
                .put("volume",confirmedVolume<0?-1:queuedVolume==null?confirmedVolume:queuedVolume)
                .put("muted",muted).put("canVolume",volume.isEnabled()).put("canMute",mute.isEnabled())
                .put("track",track).put("routeId",routeId()).put("routeStamp",routeStamp()).put("seekKey",seekKey())
                .put("position",hasClock?timeline.getProgress():-1).put("duration",hasClock?duration:-1)
                .put("canSeek",canSeek()&&!sourceBusy).put("canPlay",playPause.isEnabled()&&!sourceBusy).put("playing","pause".equals(playTarget))
                .put("canPrev",previous.isEnabled()&&!sourceBusy).put("canNext",next.isEnabled()&&!sourceBusy)
                .put("canStop",stop.isEnabled()&&!sourceBusy).put("coverLoading",coverKind==1).put("accent",musicSurface.accentColor())
                .put("displayEnabled",display.isEnabled()).put("displayHint",displayHint.getText().toString())
                .put("phoneShare",sharePhone).put("canShare",connection!=null&&(!offline||sharePhone))
                .put("sharePermission",phoneShare.allowed()).put("noticeOn",PcNoticeService.enabled())
                .put("noticeProblem",PcNoticeService.problem()).put("wallpaperOn",wallEnabled).put("wallpaperHint",wallpaperHint())
                .put("pairLabel",label.getText().toString()).put("pairReady",selectedPair!=null)
                .put("pairing",pairing).put("pairPreview",selectedPair==null?"":selectedPair.label())
                .put("btChoices",btChoices).put("bluetoothPermission",connection==null||connection.bluetooth==null||bluetoothAllowed())
                .put("pcs",pcs).put("history",recent).put("sourceId",sourceId);
            JSONObject report=reported;
            boolean sourceSupport=report!=null&&report.has("sources");
            s.put("sourceSupported",sourceSupport);
            if(report!=null){
                for(String key:new String[]{"sources","sourceMode","selectedSourceId","defaultAudioEndpoint","shuffle","repeat"})
                    if(report.has(key))s.put(key,report.opt(key));
                s.put("canShuffle",!sourceBusy&&!commandPending&&!offline&&report.optBoolean("canShuffle")&&!report.isNull("shuffle"));
                s.put("canRepeat",!sourceBusy&&!commandPending&&!offline&&report.optBoolean("canRepeat")&&!report.isNull("repeat"));
            }
            presentation.put(s);
            refreshTransfer();transfer.put(s);refreshYasb();yasb.put(s);
            compose.update(s.toString(),visibleCover,musicSurface.wallpaper(),historyDisplayed?new LinkedHashMap<>(composeThumbs):Collections.emptyMap());
        }catch(org.json.JSONException ignored){}
    }
    private void requestNotice(boolean showDetails){
        if(connection==null||noticePermissionInFlight)return;
        if(connection.bluetooth!=null&&!bluetoothAllowed()){
            Toast.makeText(this,"Разреши Bluetooth для соединения с ПК.",Toast.LENGTH_LONG).show();return;
        }
        noticeDetails=showDetails;noticeRoute=routeId();noticeStamp=routeStamp();
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            noticePermissionInFlight=true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTICE_PERMISSION);
        }else enableNotice();
    }
    private void enableNotice(){
        Connection paired=connection;if(paired==null||!Objects.equals(noticeStamp,routeStamp()))return;
        if(!PcNoticeService.notificationsAllowed(this)){
            Toast.makeText(this,"Включи уведомления Ruve Media в настройках Android.",Toast.LENGTH_LONG).show();return;
        }
        try{startForegroundService(PcNoticeService.start(this,paired.bluetooth!=null,noticeDetails,noticeRoute));}
        catch(RuntimeException e){Toast.makeText(this,"Android не запустил мини-плеер. Открой Ruve Media и повтори.",Toast.LENGTH_LONG).show();}
    }
    private void forgetPc(String id){
        if(pairing||!profilesReadable)return;
        Vault.Pc match=null;
        for(Vault.Pc pc:profiles.pcs)if(pc.id.equals(id)){match=pc;break;}
        if(match==null)return;
        int index=profiles.pcs.indexOf(match);String prior=profiles.selected;
        boolean activeRemoved=match.id.equals(prior);
        profiles.pcs.remove(match);
        if(activeRemoved)profiles.selected=profiles.pcs.isEmpty()?null:profiles.pcs.get(0).id;
        if(!saveProfiles()){profiles.pcs.add(index,match);profiles.selected=prior;return;}
        for(Vault.Route route:match.routes)if(route.connection!=null&&route.connection.bluetooth==null){
            sftp.forgetIdentity(match.id,route.connection);break;
        }
        findPhone.forget(id);
        if(activeRemoved)activateProfile();
        writeText(status,"ПК забыт");
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event){
        int key=event.getKeyCode();
        if(key==KeyEvent.KEYCODE_VOLUME_UP||key==KeyEvent.KEYCODE_VOLUME_DOWN){
            boolean up=key==KeyEvent.KEYCODE_VOLUME_UP;
            if(event.getAction()==KeyEvent.ACTION_UP&&(up?usedVolumeUp:usedVolumeDown)){
                if(up)usedVolumeUp=false;else usedVolumeDown=false;
                return true;
            }
            if(event.getAction()==KeyEvent.ACTION_DOWN&&active&&hasWindowFocus()&&connection!=null&&!networkHold.lost()&&confirmedVolume>=0&&!dragging){
                if(up)usedVolumeUp=true;else usedVolumeDown=true;
                int next=VolumeLevel.step(volume.getProgress(),up);
                if(next!=volume.getProgress())setVolume(next);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
    private void setWallpaper(boolean enabled){
        wallEnabled=enabled;Vault.Pc pc=profiles.current();
        if(pc!=null){boolean old=pc.wallpaper;pc.wallpaper=enabled;if(!saveProfiles()){pc.wallpaper=old;wallEnabled=old;}}
        if(!wallEnabled)wallpaper.clear();
        if(android.os.Build.VERSION.SDK_INT>=33)setRecentsScreenshotEnabled(!wallEnabled);
        schedule(0);
    }
    private void showPanels(){
        if(android.os.Build.VERSION.SDK_INT>=33)setRecentsScreenshotEnabled(!wallEnabled);
        if(connection!=null){writeText(status,"Подключение · "+connection.routeName());controls(false,false);
            if(connection.bluetooth!=null&&!bluetoothAllowed()&&Build.VERSION.SDK_INT>=31)requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},BLUETOOTH_PERMISSION);}
    }
    private void startScan(){
        if(pairing)return;
        clearPairPreview();
        if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanActivity();
        else requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_PERMISSION);
    }
    private void scanActivity(){startActivityForResult(new Intent(this,QrScanActivity.class),SCAN_QR);}
    private void openImage(){
        if(pairing)return;
        clearPairPreview();
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("image/*");
        try{startActivityForResult(i,IMAGE_QR);}
        catch(android.content.ActivityNotFoundException e){writeText(status,"Нет приложения для выбора изображений. Можно вставить код вручную.");}
    }
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] result){
        super.onRequestPermissionsResult(request,names,result);
        if(request==NOTICE_PERMISSION){
            noticePermissionInFlight=false;
            if(result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)enableNotice();
            else Toast.makeText(this,"Без разрешения мини-плеер в шторке выключен.",Toast.LENGTH_LONG).show();
        }
        if(request==BLUETOOTH_PERMISSION){
            PairCode target=pendingBluetooth;pendingBluetooth=null;
            if(result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED){
                if(target!=null)chooseBluetooth(target);else schedule(0);
            }else writeText(status,"Разреши доступ к устройствам поблизости для Bluetooth.");
        }
        if(request==CAMERA_PERMISSION){
            if(result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)scanActivity();
            else writeText(status,"Камера не разрешена. Выбери изображение с QR или вставь код.");
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(sftp.result(request,result,data)||transfer.result(request,result,data))return;
        if(result!=RESULT_OK||data==null)return;
        if(request==SCAN_QR){acceptCode(data.getStringExtra("ruve-pair-qr"));return;}
        if(request!=IMAGE_QR||data.getData()==null)return;
        final Uri selected=data.getData();
        io.execute(()->{
            try{
                String qr=readImage(selected);
                if(qr==null)throw new IOException("QR не найден. Попробуй более чёткое изображение.");
                onUi(()->acceptCode(qr));
            }catch(Exception ex){onUi(()->writeText(status,ex instanceof IOException&&ex.getMessage()!=null?ex.getMessage():"Не удалось прочитать изображение."));}
        });
    }
    private String readImage(Uri uri)throws IOException{
        byte[] contents;
        try(InputStream input=getContentResolver().openInputStream(uri);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(input==null)throw new IOException("Не удалось открыть изображение.");
            byte[] chunk=new byte[8192];int n,total=0;
            while((n=input.read(chunk))!=-1){total+=n;if(total>16_000_000)throw new IOException("Изображение больше 16 МБ.");out.write(chunk,0,n);}
            contents=out.toByteArray();
        }
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(contents,0,contents.length,o);
        if(o.outWidth<8||o.outHeight<8)throw new IOException("Файл не распознан как изображение.");
        o.inSampleSize=1;
        while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>1650)o.inSampleSize*=2;
        o.inJustDecodeBounds=false;
        Bitmap bmp=BitmapFactory.decodeByteArray(contents,0,contents.length,o);
        if(bmp==null)throw new IOException("Не удалось прочитать изображение.");
        try{
            int w=bmp.getWidth(),h=bmp.getHeight();
            if((long)w*h>4_000_000)throw new IOException("Изображение слишком большое.");
            int[] pixels=new int[w*h];bmp.getPixels(pixels,0,w,0,0,w,h);
            return QrCodec.fromPixels(pixels,w,h);
        }finally{bmp.recycle();}
    }
    private void acceptCode(String raw){
        if(pairing||connection!=null&&!adding)return;
        clearPairPreview();
        try{
            PairCode p=PairCode.parse(raw);selectedPair=p;
            pairConfirm.setVisibility(View.VISIBLE);
            writeText(status,"Код принят: "+p.label()+". Подключи выбранный ПК.");
        }catch(IOException ex){selectedPair=null;pairConfirm.setVisibility(View.GONE);writeText(status,ex.getMessage());}
    }
    private void clearPairPreview(){
        selectedPair=null;btPairTarget=null;bluetoothOptions.clear();btChoices=new JSONArray();pairConfirm.setVisibility(View.GONE);
    }
    private void manualEntry(String raw){
        if(pairing)return;
        clearPairPreview();
        try{
            JSONObject entry=new JSONObject(raw);
            selectedPair=PairCode.manual(entry.getString("host"),entry.getString("pin"),entry.getString("code"));
            writeText(status,"Код принят. Подтверди подключение к ПК.");
        }catch(Exception ex){writeText(status,ex.getMessage()==null?"Не удалось проверить параметры подключения.":ex.getMessage());}
    }
    private void pair(){if(selectedPair!=null)pair(selectedPair);}
    private boolean bluetoothAllowed(){return Build.VERSION.SDK_INT<31||checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;}
    private void pair(PairCode target){
        if(target.bluetooth()){
            if(!bluetoothAllowed()){
                pendingBluetooth=target;
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},BLUETOOTH_PERMISSION);
            }else chooseBluetooth(target);
        }else pair(target,null);
    }
    private void chooseBluetooth(PairCode target){
        try{
            List<android.bluetooth.BluetoothDevice> peers=BluetoothLink.peers();
            if(peers.isEmpty()){writeText(status,"Сначала свяжи телефон и ПК в настройках Bluetooth обеих систем.");return;}
            Map<String,Integer> names=new HashMap<>();
            for(android.bluetooth.BluetoothDevice p:peers){String n=p.getName();if(n!=null)names.put(n,1+names.getOrDefault(n,0));}
            bluetoothOptions.clear();btChoices=new JSONArray();btPairTarget=target;
            for(android.bluetooth.BluetoothDevice p:peers){
                if(bluetoothOptions.size()>=24)break;
                String name=p.getName(),address=p.getAddress();
                if(name!=null&&name.length()>80)name=name.substring(0,80);
                boolean suffix=name==null||names.getOrDefault(name,0)>1;
                String title=(name==null?"Устройство":name)+(suffix?" · "+address.substring(Math.max(0,address.length()-5)):"");
                String id=UUID.randomUUID().toString();bluetoothOptions.put(id,address);
                btChoices.put(new JSONObject().put("id",id).put("label",title));
            }
        }catch(Exception e){writeText(status,"Включи Bluetooth и разреши доступ к устройствам поблизости.");}
    }
    private void pair(PairCode target,String bluetooth){
        if(pairing||!profilesReadable)return;
        String device=label.getText().toString().trim();
        if(device.isEmpty()||device.length()>40){writeText(status,"Введи имя телефона длиной до 40 символов.");return;}
        if(profiles.pcs.size()>=16){writeText(status,"Сохранилось 16 компьютеров. Сначала удали один ненужный.");return;}
        pairing=true;
        writeText(status,"Проверяю защищённое соединение: "+target.label()+"…");
        io.execute(()->{
            try{
                Connection paired=Connection.pair(target,device,bluetooth,()->onUi(()->writeText(status,"ПК найден. Подтверди запрос в окне Windows…")));
                String verified=null;
                try{verified=PcIdentity.verified(paired.state(),paired.pin);}catch(Exception ignored){}
                String proof=verified;
                onUi(()->{
                    pairing=false;
                    try{
                        Vault.State staged=vault.list();
                        Vault.attach(staged,paired,proof);vault.save(staged);profiles=staged;activateProfile();
                    }catch(Exception e){writeText(status,e.getMessage()==null?"Не удалось сохранить ПК.":e.getMessage());}
                });
            }catch(Exception e){onUi(()->{pairing=false;writeText(status,NetworkDiagnosis.message(this,e,target));});}
        });
    }
    private void schedule(long delay){ui.removeCallbacks(pollTick);if(active&&!destroyed)ui.postDelayed(pollTick,delay);}
    private void controls(boolean online,boolean media){
        showDisplay(online);previous.setEnabled(online&&media);next.setEnabled(online&&media);
        playPause.setEnabled(online&&media);stop.setEnabled(false);
        if(!online){skipPosition.clear();confirmedVolume=-1;volume.setEnabled(false);writeText(volumeText,"Уровень с ПК недоступен");mute.setEnabled(false);muteKnown=false;track=null;hasClock=false;timeline.setProgressTintList(ColorStateList.valueOf(TEXT));timeline.setThumbTintList(ColorStateList.valueOf(TEXT));timeline.setProgressBackgroundTintList(ColorStateList.valueOf(0x33ffffff));timeline.setEnabled(false);updateTimeline();}
    }
    private void closeRecent(){
        historyDisplayed=false;thumbsEpoch++;
        for(Future<?> task:thumbnailTasks)task.cancel(true);
        thumbnailTasks.clear();composeThumbIds.clear();composeThumbs.clear();
    }
    private void loadComposeThumbnails(){
        if(!historyDisplayed)return;
        List<CoverHistory.Entry> entries=history.recent();
        Set<String> visible=new HashSet<>();
        for(CoverHistory.Entry entry:entries)visible.add(entry.track);
        composeThumbs.keySet().retainAll(visible);composeThumbIds.keySet().retainAll(visible);
        thumbnailTasks.removeIf(Future::isDone);
        for(CoverHistory.Entry row:entries){
            if(row.data==null||row.id==null||row.id.equals(composeThumbIds.get(row.track)))continue;
            if(thumbnailTasks.size()>=CoverHistory.LIMIT)break;
            composeThumbIds.put(row.track,row.id);
            int epoch=thumbsEpoch;
            thumbnailTasks.add(thumbnailIo.submit(()->{
                BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=4;
                Bitmap decoded=BitmapFactory.decodeByteArray(row.data,0,row.data.length,o);
                if(decoded!=null)ui.post(()->{
                    if(!destroyed&&historyDisplayed&&epoch==thumbsEpoch&&row.id.equals(composeThumbIds.get(row.track))){
                        composeThumbs.put(row.track,decoded);publish();
                    }else decoded.recycle();
                });
            }));
        }
    }
    private void leaveCover(int direction){
        swapDirection=direction;swapTrack=track;fallback(true);
    }
    private void finishCoverMotion(boolean returning){swapDirection=0;swapTrack=null;}
    private void fallback(boolean loading){
        int kind=loading?1:0;
        if(coverKind==kind)return;
        coverKind=kind;
        shownArtwork=null;visibleCover=null;musicSurface.setArtwork(null);
    }
    private void resetArtwork(boolean clearHistory){
        if(clearHistory){closeRecent();history.clear();sourceIdentity=null;}coverTransition.clear();wantedArtwork=null;lastArtworkFailure=null;
        artGeneration++;swapDirection=0;swapTrack=null;fallback(false);
    }
    private Bitmap decodeCover(byte[] data){
        if(data==null)return null;
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,bounds);
        if(bounds.outWidth<=0||bounds.outHeight<=0||bounds.outWidth>320||bounds.outHeight>320)return null;
        return BitmapFactory.decodeByteArray(data,0,data.length);
    }
    private void showCover(String id,Bitmap image){
        coverKind=2;shownArtwork=id;visibleCover=image;
        PcNoticeService.activityCover(connection,track,id,image);
        musicSurface.setArtwork(image);
        if(swapDirection!=0)finishCoverMotion(java.util.Objects.equals(swapTrack,track));
    }
    private void loadCover(Connection c,String confirmedTrack,String id,String name,boolean forceDownload){
        if(!forceDownload){
            byte[] saved=history.find(confirmedTrack,id);
            Bitmap cached=decodeCover(saved);
            if(cached!=null){showCover(id,cached);return;}
        }
        if(requestingArt)return;
        if(id.equals(lastArtworkFailure)&&SystemClock.elapsedRealtime()-lastArtworkFailureAt<3000){fallback(false);finishCoverMotion(java.util.Objects.equals(swapTrack,track));return;}
        requestingArt=true;
        final int generation=artGeneration;
        artworkIo.execute(()->{
            byte[] bytes=null;Bitmap bitmap=null;
            try{if(connection==c){bytes=c.art(id);bitmap=decodeCover(bytes);}}catch(Exception ignored){}
            final byte[] received=bytes;final Bitmap image=bitmap;
            onUi(()->{
                requestingArt=false;
                if(connection!=c||!active||networkHold.lost()||!CoverTransition.matches(generation,artGeneration,id,wantedArtwork,confirmedTrack,track)){
                    if(image!=null)image.recycle();
                    if(connection!=null)schedule(0);
                    return;
                }
                if(image!=null){
                    history.record(confirmedTrack,id,name,received);
                    loadComposeThumbnails();
                    lastArtworkFailure=null;showCover(id,image);
                }else{
                    lastArtworkFailure=id;lastArtworkFailureAt=SystemClock.elapsedRealtime();fallback(false);finishCoverMotion(java.util.Objects.equals(swapTrack,track));
                }
            });
        });
    }
    private void poll(){
        if(!active||connection==null||polling||connection.bluetooth!=null&&!bluetoothAllowed())return;
        if(writingVolume||commandPending){schedule(65);return;}
        polling=true;Connection c=connection;int revision=mutationSerial, volumeRevision=volumeSerial;
        long requested=SystemClock.elapsedRealtime();
        io.execute(()->{
            try{
                JSONObject s;
                if(sharePhone&&active&&connection==c){
                    if(!phoneShare.allowed()){
                        onUi(()->{sharePhone=false;phoneShare.clear();updatePhoneShareButton();});
                        s=c.state();
                    }else {
                        JSONObject reply;
                        try{reply=c.phoneState(phoneShare.snapshot());}
                        catch(SecurityException revoked){
                            reply=null;
                            onUi(()->{
                                sharePhone=false;phoneShare.clear();updatePhoneShareButton();
                                Toast.makeText(this,"Android не разрешил чтение активной медиасессии.",Toast.LENGTH_LONG).show();
                            });
                        }
                        catch(Connection.Response ex){
                            if(ex.status!=404)throw ex;
                            reply=null;
                            onUi(()->{
                                sharePhone=false;phoneShare.clear();updatePhoneShareButton();
                                Toast.makeText(this,"Для медиа телефона обнови Ruve Media на ПК.",Toast.LENGTH_LONG).show();
                            });
                        }
                        if(reply==null)s=c.state();
                        else {
                            s=reply.getJSONObject("state");
                            if(sharePhone&&active&&connection==c)
                                try{phoneShare.perform(reply.optJSONObject("command"));}catch(RuntimeException ignored){}
                        }
                    }
                }else s=c.state();
                final JSONObject latest=s;final long received=SystemClock.elapsedRealtime();
                String id=s.isNull("artworkId")?null:s.optString("artworkId",null);
                onUi(()->{
                    polling=false;
                    if(connection==c&&active){
                        if(revision==mutationSerial){
                            networkRecovered();reported=latest;sourceId=latest.optString("sourceId",null);
                            refreshPresentation();
                            sourceBusy=false;
                            if(!profileProofAttempted){
                                profileProofAttempted=true;rememberAddress(c);rememberIdentity(c,latest);
                            }
                            draw(latest,id,volumeRevision==volumeSerial);
                            wallpaper.update(c,wallEnabled&&latest.optBoolean("wallpaperAvailable",false));
                            PcNoticeService.activityState(c,latest,requested,received);
                            if(visibleCover!=null&&shownArtwork!=null&&track!=null)
                                PcNoticeService.activityCover(c,track,shownArtwork,visibleCover);
                        }
                        schedule(revision==mutationSerial?(presentationOpen?(c.bluetooth==null?1600:2400):(c.bluetooth==null?650:1100)):25);
                    }
                    if(connection!=c)schedule(0);
                });
            }catch(Exception e){onUi(()->{
                polling=false;
                if(connection==c&&active)networkFailed(e);
                else if(connection!=c)schedule(0);
            });}
        });
    }
    private void draw(JSONObject s,String id,boolean freshVolume){
        String t=s.isNull("title")?null:s.optString("title",null), a=s.isNull("artist")?"":s.optString("artist","");
        String playing=s.optString("playback","Unavailable");
        writeText(status,"Подключено · "+connection.routeName());
        writeText(title,t==null||t.isEmpty()?"Нет активной композиции":t);writeText(artist,a);
        boolean isPlaying=playing.equals("Playing");
        playTarget=isPlaying?"pause":"play";
        playPause.icon(isPlaying?"pause":"play");
        playPause.setContentDescription(isPlaying?"Пауза":"Воспроизвести");
        // Known Windows protocol supports display-off even without a media session.
        displaySupported=s.optBoolean("canDisplayOff",true);
        controls(true,!playing.equals("Unavailable"));
        track=s.optString("track","");
        if(!PairCode.PIN.matcher(track).matches())track=null;
        if(dragTrack!=null&&!dragTrack.equals(track)){seeking=false;dragTrack=null;}
        if(seekTrack!=null&&!seekTrack.equals(track))clearSeek();
        guardedSkip=!s.isNull("canPrevious")&&!s.isNull("canNext");
        previous.setEnabled(!commandPending&&track!=null&&s.optBoolean("canPrevious",true));
        next.setEnabled(!commandPending&&track!=null&&s.optBoolean("canNext",true));
        stop.setEnabled(!commandPending&&track!=null&&s.optBoolean("canStop"));
        playPause.setEnabled(!commandPending&&track!=null&&s.optBoolean(isPlaying?"canPause":"canPlay"));
        duration=s.optInt("durationMs",-1);position=s.optInt("positionMs",-1);
        seekMin=s.optInt("seekMinMs",-1);seekMax=s.optInt("seekMaxMs",-1);
        hasClock=duration>0&&position>=0;
        skipPosition.observe(track,position,SystemClock.elapsedRealtime());
        rate=isPlaying?Math.max(0,Math.min(4,s.optDouble("rate",0))):0;sampled=SystemClock.elapsedRealtime();
        if(seekTrack!=null&&hasClock&&Math.abs(position-MediaSync.predicted(seekTarget,duration,rate,sampled-seekAt))<=650)clearSeek();
        timeline.setEnabled(canSeek());
        if(!seeking&&hasClock)timeline.setMax(duration);
        updateTimeline();
        int v=s.optInt("volume",-1);
        if(freshVolume){confirmedVolume=VolumeLevel.confirmed(v);volume.setEnabled(confirmedVolume>=0);}
        muteKnown=!s.isNull("muted");mute.setEnabled(muteKnown&&!commandPending);
        if(freshVolume&&!dragging&&!writingVolume){

            if(confirmedVolume>=0)volume.setProgress(confirmedVolume);
            writeText(volumeText,confirmedVolume>=0?confirmedVolume+"%":"Уровень с ПК недоступен");
        }
        muted=s.optBoolean("muted",false);
        writeText(mute,muted?"Со звуком":"Без звука");
        mute.setContentDescription(muted?"Включить звук на ПК":"Отключить звук на ПК");
        if(track==null||"Unavailable".equals(playing)){resetArtwork(false);return;}
        String source=s.optString("sourceId",s.optString("source",null));
        if(source!=null&&!source.equals(sourceIdentity)){closeRecent();history.clear();sourceIdentity=source;}
        history.remember(track,id,t);
        if(isPlaying)history.heard(track);
        int transition=coverTransition.confirm(track,SystemClock.elapsedRealtime());
        if(transition==CoverTransition.WAIT||(swapDirection!=0&&java.util.Objects.equals(swapTrack,track)&&skipPosition.pending()))return;
        boolean changedNext=transition==CoverTransition.NEXT;
        if(!java.util.Objects.equals(id,wantedArtwork)){artGeneration++;wantedArtwork=id;}
        if(id==null||!PairCode.PIN.matcher(id).matches()){
            fallback(false);finishCoverMotion(java.util.Objects.equals(swapTrack,track));return;
        }
        if(id.equals(shownArtwork)){
            if(swapDirection!=0)finishCoverMotion(java.util.Objects.equals(swapTrack,track));
            return;
        }
        if(changedNext||lastArtworkFailure==null||!id.equals(lastArtworkFailure)||SystemClock.elapsedRealtime()-lastArtworkFailureAt>=3000)fallback(true);
        loadCover(connection,track,id,t,changedNext);
    }
    private static String time(int ms){int sec=Math.max(0,ms/1000);return String.format(java.util.Locale.ROOT,"%d:%02d",sec/60,sec%60);}
    private void timeText(int ms){
        int sec=Math.max(0,ms/1000),total=Math.max(0,duration/1000);
        if(sec!=clockSecond){clockSecond=sec;writeText(clocks,time(ms));}
        if(total!=totalSecond){totalSecond=total;writeText(totalClock,time(duration));}
    }
    private void clearClockText(String current,String total){
        clockSecond=Integer.MIN_VALUE;totalSecond=Integer.MIN_VALUE;
        writeText(clocks,current);writeText(totalClock,total);
    }
    private boolean canSeek(){return !networkHold.lost()&&hasClock&&track!=null&&seekMin>=0&&seekMax>seekMin&&!commandPending&&!skipPosition.pending();}
    private void updateTimeline(){
        if(seeking||networkHold.lost())return;
        if(skipPosition.expire(SystemClock.elapsedRealtime()))timeline.setEnabled(canSeek());
        if(skipPosition.pending()){
            if(timeline.getProgress()!=0)timeline.setProgress(0);clearClockText("0:00","");seekHint.setVisibility(View.GONE);return;
        }
        if(!hasClock){if(timeline.getProgress()!=0)timeline.setProgress(0);clearClockText("Позиция недоступна","");seekHint.setVisibility(View.GONE);return;}
        long delta=Math.max(0,SystemClock.elapsedRealtime()-sampled);
        if(seekTrack!=null&&SystemClock.elapsedRealtime()>=seekUntil&&!commandPending)clearSeek();
        int guessed=seekTrack!=null?MediaSync.predicted(seekTarget,duration,rate,SystemClock.elapsedRealtime()-seekAt):MediaSync.predicted(position,duration,rate,delta);
        if(timeline.getProgress()!=guessed)timeline.setProgress(guessed);timeText(guessed);
        int hint=seekMin<0||seekMax<=seekMin?View.VISIBLE:View.GONE;
        if(seekHint.getVisibility()!=hint)seekHint.setVisibility(hint);
    }
    private void sendSeek(int value,String target){
        if(target==null||!target.equals(track)||!hasClock||seekMin<0||seekMax<=seekMin){updateTimeline();return;}
        if(commandPending||skipPosition.pending())return;
        seekTarget=Math.max(seekMin,Math.min(seekMax,value));seekTrack=target;
        seekAt=SystemClock.elapsedRealtime();seekUntil=seekAt+1600;
        command("seek",seekTarget,target);
    }
    private void clearSeek(){seekTrack=null;seekUntil=0;}
    private void skip(String name){
        if(track==null||networkHold.lost()||commandPending)return;
        long now=SystemClock.elapsedRealtime();
        int known=hasClock?MediaSync.predicted(position,duration,rate,now-sampled):-1;
        skipPosition.start(track,known,now);
        clearSeek();seeking=false;dragTrack=null;
        updateTimeline();
        artGeneration++;
        if("next".equals(name))coverTransition.start(track,SystemClock.elapsedRealtime());
        else coverTransition.clear();
        leaveCover("next".equals(name)?-1:1);
        command(name,null,guardedSkip||sourceId!=null?track:null);
    }
    private void setVolume(int value){
        if(connection==null||networkHold.lost()||confirmedVolume<0)return;
        queuedVolume=VolumeLevel.clamp(value);volumeSerial++;
        volume.setProgress(queuedVolume);writeText(volumeText,queuedVolume+"% · отправляю");
        flushVolume();
    }
    private void flushVolume(){
        Connection c=connection;
        if(c==null||networkHold.lost()||queuedVolume==null||writingVolume)return;
        int value=queuedVolume;queuedVolume=null;writingVolume=true;
        io.execute(()->{
            Exception failure=null;
            try{if(connection==c)c.action("volume",value,null);}catch(Exception e){failure=e;}
            final Exception error=failure;
            onUi(()->{
                if(connection==c){
                    writingVolume=false;
                    volumeSerial++;
                    if(error!=null&&queuedVolume==null){
                        
                        if(confirmedVolume>=0){volume.setProgress(confirmedVolume);writeText(volumeText,confirmedVolume+"% · не применилось");}
                        if(transportFailure(error)){networkFailed(error);return;}
                        writeText(status,failure(error));
                    }
                }
                if(connection==c){flushVolume();schedule(30);}
            });
        });
    }
    private void command(String name,Integer value){command(name,value,null);}
    private void command(String name,Integer value,String target){
        Connection c=connection;if(c==null||networkHold.lost())return;
        boolean displayAction="display-off".equals(name);
        if(displayAction){
            if(!active||displayPending||displayRejected||!displaySupported)return;
            displayPending=true;showDisplay(true);
        }
        String targetSource=target==null?null:sourceId;
        boolean skipping="previous".equals(name)||"next".equals(name);
        boolean guard=target!=null||"mute".equals(name)||skipping;
        if(guard&&commandPending)return;
        if("stop".equals(name)||"pause".equals(name)||"play".equals(name)){
            skipPosition.clear();updateTimeline();
        }
        if(guard){mutationSerial++;commandPending=true;previous.setEnabled(false);next.setEnabled(false);stop.setEnabled(false);playPause.setEnabled(false);timeline.setProgressTintList(ColorStateList.valueOf(TEXT));timeline.setThumbTintList(ColorStateList.valueOf(TEXT));timeline.setProgressBackgroundTintList(ColorStateList.valueOf(0x33ffffff));timeline.setEnabled(false);mute.setEnabled(false);}
        io.execute(()->{
            try{if(connection==c&&(!displayAction||active))c.action(name,value,target,targetSource);onUi(()->{if(connection==c){
                if(displayAction){displayPending=false;showDisplay(!networkHold.lost());}
                if(guard){mutationSerial++;commandPending=false;}
                if(skipping)skipPosition.ack(SystemClock.elapsedRealtime());
                schedule(20);
            }});}
            catch(Exception e){onUi(()->{if(connection==c){
                if(displayAction){
                    displayPending=false;
                    if(e instanceof Connection.Response&&(((Connection.Response)e).status==404||((Connection.Response)e).status==409))
                        displayRejected=true;
                    showDisplay(!networkHold.lost());
                }
                if(guard){mutationSerial++;commandPending=false;}if("seek".equals(name))clearSeek();if("next".equals(name))coverTransition.clear();
                if(skipping){skipPosition.clear();timeline.setEnabled(canSeek());
                    if(coverKind==2)finishCoverMotion(true);
                }
                if(transportFailure(e)){networkFailed(e);return;}
                writeText(status,failure(e));updateTimeline();schedule(skipping?25:220);}});}
        });
    }
    private String failure(Exception e){
        if(connection!=null&&connection.bluetooth!=null&&!(e instanceof Connection.Response)&&!(e instanceof javax.net.ssl.SSLException))
            return "Нет ответа по Bluetooth. Проверь системное сопряжение и доступ Ruve Media на ПК.";
        if(connection!=null&&PairCode.isTailnet(connection.host)&&(e instanceof java.net.SocketTimeoutException||e instanceof java.net.ConnectException||e instanceof java.net.NoRouteToHostException))
            return "Нет ответа по Tailscale. Проверь VPN на обоих устройствах и доступ на адресе Tailscale ПК.";
        return NetworkDiagnosis.message(this,e,null);
    }
}
