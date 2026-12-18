package dev.ruve.media;

// UI-only transition; skipping never sends a separate seek to the player.
final class SkipPosition {
    private String oldTrack;
    private int oldPosition;
    private long deadline;
    private boolean accepted;
    void start(String track,int position,long now){
        oldTrack=track;oldPosition=position;deadline=now+5200;accepted=false;
    }
    void ack(long now){
        if(pending()){accepted=true;deadline=now+1700;}
    }
    void observe(String track,int position,long now){
        if(!pending()||expire(now)||!accepted)return;
        if(track==null||!oldTrack.equals(track)||position>=0&&position<=950&&oldPosition-position>=900)clear();
    }
    boolean pending(){return oldTrack!=null;}
    boolean expire(long now){
        if(!pending()||now<deadline)return false;
        clear();return true;
    }
    void clear(){oldTrack=null;accepted=false;deadline=0;}
}
