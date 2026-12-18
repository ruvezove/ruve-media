package dev.ruve.media;

final class SliderStateRules {
    private SliderStateRules(){}
    static float visible(float remote,Float editing,Float pending){
        float v=editing!=null?editing:pending!=null?pending:remote;
        return Math.min(1f,Math.max(0f,v));
    }
    static boolean confirmed(float remote,float target,float tolerance){
        return Math.abs(remote-target)<=tolerance;
    }
}
