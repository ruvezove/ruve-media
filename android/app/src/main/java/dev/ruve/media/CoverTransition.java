package dev.ruve.media;

final class CoverTransition {
    static final int NORMAL=0,WAIT=1,NEXT=2;
    private String oldTrack;
    private long end;
    void start(String track,long now){oldTrack=track;end=now+1900;}
    int confirm(String track,long now){
        if(oldTrack==null)return NORMAL;
        if(!oldTrack.equals(track)){clear();return NEXT;}
        if(now<end)return WAIT;
        clear();return NORMAL;
    }
    void clear(){oldTrack=null;end=0;}
    static boolean matches(int ticket,int current,String id,String wanted,String expectedTrack,String track){
        return ticket==current&&id.equals(wanted)&&expectedTrack.equals(track);
    }
}
