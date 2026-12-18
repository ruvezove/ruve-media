package dev.ruve.media;
final class MediaSync {
    static int predicted(int position,int duration,double rate,long elapsed){
        if(!Double.isFinite(rate))rate=0;
        return (int)Math.max(0,Math.min(duration,position+Math.min(Math.max(0,elapsed),1500)*Math.max(0,Math.min(4,rate))));
    }
}
