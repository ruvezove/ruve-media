package dev.ruve.media;
public final class PcNoticeTimelineTest {
    static void yes(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        PcNoticeTimeline playing=new PcNoticeTimeline("Playing",2000,10000,1.5,100,9000,100);
        yes(playing.position==2000&&playing.duration==10000&&playing.sampled==100);
        yes(playing.projected(1100)==3500);
        yes(playing.projected(10000)==10000);
        yes(playing.seekable(1100)&&playing.limit(6000,1100)==6000);
        yes(playing.limit(1,1100)==100&&playing.limit(10000,1100)==9000);
        yes(playing.limit(-1,1100)==null&&playing.limit(10001,1100)==null);
        yes(playing.limit(6000,5601)==null&&playing.limit(6000,50)==null);
        PcNoticeTimeline paused=new PcNoticeTimeline("Paused",4550,8000,1,0,8000,100);
        yes(paused.speed==0&&paused.projected(1500)==4550&&paused.seekable(1500));
        yes(!new PcNoticeTimeline("Buffering",2000,8000,1,0,8000,100).seekable(1500));
        yes(!new PcNoticeTimeline("Playing",2000,-1,1,0,8000,100).seekable(1500));
        yes(!new PcNoticeTimeline("Playing",2000,8000,1,-1,8000,100).seekable(1500));
        yes(!new PcNoticeTimeline("Playing",2000,8000,1,0,9000,100).seekable(1500));
        yes(!new PcNoticeTimeline("Playing",-1,8000,1,0,8000,100).seekable(1500));
        PcNoticeGate gate=new PcNoticeGate();gate.install("trackA",PcNoticeGate.SEEK);
        int old=gate.revision();yes(gate.begin("seek",old)&&!gate.begin("seek",old));
        gate.complete();gate.install("trackB",PcNoticeGate.SEEK);
        yes(!gate.begin("seek",old)&&gate.begin("seek",gate.revision()));
        PcNoticeTimeline.Pending pending=new PcNoticeTimeline.Pending();
        pending.offer("A",1300);pending.offer("A",4900);
        yes(pending.take("A")==4900&&pending.take("A")==null);
        pending.offer("A",1900);yes(pending.take("B")==null&&pending.take("A")==null);
        System.out.println("17 system media timeline and seek checks passed");
    }
}
