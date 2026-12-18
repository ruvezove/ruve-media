package dev.ruve.media;
public final class VolumeLevelTest{
    static void eq(int want,int got){if(want!=got)throw new AssertionError(want+" != "+got);}
    public static void main(String[] args){
        eq(5,VolumeLevel.step(0,true));eq(0,VolumeLevel.step(1,false));
        eq(100,VolumeLevel.step(99,true));eq(48,VolumeLevel.step(53,false));
        eq(0,VolumeLevel.confirmed(0));eq(100,VolumeLevel.confirmed(100));
        eq(-1,VolumeLevel.confirmed(-1));eq(-1,VolumeLevel.confirmed(101));
        System.out.println("8 volume-level checks passed");
    }
}
