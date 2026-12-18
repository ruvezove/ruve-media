package dev.ruve.media;

final class PcNoticeTimeline {
    static final long LIMIT=86_400_000;
    final long position,duration,sampled;
    final float speed;
    private final long minimum,maximum;
    private final boolean valid;
    PcNoticeTimeline(String state,long position,long duration,double rate,long minimum,long maximum,long sampled){
        this.duration=duration>0&&duration<=LIMIT?duration:-1;
        this.position=position>=0&&position<=LIMIT&&(this.duration<0||position<=this.duration)?position:-1;
        this.minimum=minimum;this.maximum=maximum;this.sampled=sampled;
        this.speed="Playing".equals(state)&&this.position>=0?
            Math.min(4f,Math.max(0f,Double.isFinite(rate)?(float)rate:0f)):0f;
        valid=("Playing".equals(state)||"Paused".equals(state)||"Stopped".equals(state))&&
            this.position>=0&&this.duration>0&&minimum>=0&&maximum>minimum&&maximum<=this.duration;
    }
    boolean seekable(long now){return valid&&now>=sampled&&now-sampled<=5500;}
    Integer limit(long target,long now){
        if(!seekable(now)||target<0||target>duration)return null;
        return (int)Math.min(maximum,Math.max(minimum,target));
    }
    long projected(long now){
        if(position<0)return -1;
        return Math.min(duration>0?duration:LIMIT,position+(long)(Math.max(0,now-sampled)*speed));
    }

    static final class Pending {
        private String track;
        private long position;
        void offer(String track,long position){this.track=track;this.position=position;}
        Long take(String expected){
            Long result=track!=null&&track.equals(expected)?position:null;
            clear();return result;
        }
        void clear(){track=null;}
    }
}
