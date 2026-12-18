package dev.ruve.media;
final class CoverMotion {
    static float drag(float dx,float width){
        float limit=Math.max(0,width*.94f);
        return Math.max(-limit,Math.min(limit,dx));
    }
    static float outgoing(int direction,float width){return Math.signum(direction)*width;}
    static float incoming(int direction,boolean returning,float width){return (returning?1:-1)*Math.signum(direction)*width;}
    static float mix(float from,float to,float fraction){return from+(to-from)*fraction;}
}
