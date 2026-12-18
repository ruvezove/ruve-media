package dev.ruve.media;

import android.app.Notification;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Separate system consent from the existing media-control listener. */
public final class PhoneNoticePermission extends NotificationListenerService {
    private static PhoneNoticeRemote view;
    static void attach(PhoneNoticeRemote remote){view=remote;}
    static void detach(PhoneNoticeRemote remote){if(view==remote)view=null;}
    @Override public void onListenerDisconnected(){
        if(view!=null)view.disconnected();
        super.onListenerDisconnected();
    }
    @Override public void onNotificationPosted(StatusBarNotification item,RankingMap current){
        PhoneNoticeRemote active=view;
        if(active==null||item==null||current==null)return;
        Notification n=item.getNotification();
        if(n==null)return;
        // Intent/actions, extras, sender, text, title, and notification identifiers are never read.
        // The key is used only for OS ranking lookup, never retained or sent.
        Ranking rank=new Ranking();
        if(!current.getRanking(item.getKey(),rank)||rank.getChannel()==null)return;
        int override=rank.getLockscreenVisibilityOverride();
        int channel=rank.getChannel().getLockscreenVisibility();
        boolean publicVisibility=n.visibility==Notification.VISIBILITY_PUBLIC
            &&(override==Notification.VISIBILITY_PUBLIC||override==Ranking.VISIBILITY_NO_OVERRIDE)
            &&channel!=Notification.VISIBILITY_PRIVATE&&channel!=Notification.VISIBILITY_SECRET;
        active.posted(item.getPackageName(),item.getUser(),publicVisibility,n.flags,n.category);
    }
}
