package dev.ruve.media;

final class NoticeRecovery {
    static final long GRACE_MS=5000;
    static boolean expired(long now,long loss){return loss>=0&&now-loss>=GRACE_MS;}
    static boolean holdTrack(long now,long until,String old,String incoming,String playback,int bits){
        if(until<=now||old==null)return false;
        if(incoming==null||"Buffering".equals(playback)||bits==0)return true;
        return old.equals(incoming)&&now<until-GRACE_MS+650;
    }
    static long freeze(PcNoticeTimeline time,long now){
        return time.projected(now);
    }
}
