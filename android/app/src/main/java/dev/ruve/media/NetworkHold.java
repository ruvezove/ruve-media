package dev.ruve.media;

final class NetworkHold {
    static final long GRACE=5000;
    private int ticket;
    private long since;
    private boolean lost,clear;
    int fail(long now,boolean permanent){
        if(!lost){lost=true;clear=false;since=now;ticket++;}
        if(permanent)clear=true;
        return ticket;
    }
    boolean expire(int lease,long now){
        if(lease!=ticket||!lost)return false;
        if(now-since>=GRACE)clear=true;
        return clear;
    }
    long delay(long now){return Math.max(0,GRACE-(now-since));}
    boolean lost(){return lost;}
    boolean cleared(){return clear;}
    int ticket(){return ticket;}
    void recover(){if(lost)ticket++;lost=false;clear=false;}
}
