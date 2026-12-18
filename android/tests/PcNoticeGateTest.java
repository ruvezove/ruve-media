package dev.ruve.media;
public final class PcNoticeGateTest {
    static void yes(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        PcNoticeGate g=new PcNoticeGate();
        yes(!PcNoticeGate.mayStart(false,true,false,true)); // cold action cannot start a session
        yes(!PcNoticeGate.mayStart(true,false,false,true));
        yes(!PcNoticeGate.mayStart(true,true,true,false));
        yes(PcNoticeGate.mayStart(true,true,false,false));
        yes(PcNoticeGate.mayStart(true,true,true,true));
        yes(!g.begin("next",g.revision()));
        int playing=PcNoticeGate.controls("Playing",true,true,true,true);
        yes((playing&PcNoticeGate.PAUSE)!=0&&(playing&PcNoticeGate.PLAY)==0);
        yes(PcNoticeGate.controls("Stopped",false,false,true,true)==PcNoticeGate.PLAY);
        yes(PcNoticeGate.controls("Unavailable",true,true,true,true)==0);
        g.install("A",playing);
        int old=g.revision();
        yes(!g.begin("shell",old)&&!g.begin("play",old));
        yes(g.begin("next",old)&&g.busy()&&g.buttons()==playing);
        yes(!g.begin("next",g.revision()));
        g.complete();yes(g.track()==null&&g.buttons()==0);
        g.install("B",playing);
        yes(!g.begin("previous",old));
        yes(g.begin("previous",g.revision()));
        g.complete();g.install(null,0);yes(!g.begin("pause",g.revision()));
        yes(!NoticeRecovery.expired(5099,100));
        yes(NoticeRecovery.expired(5100,100));
        yes(!NoticeRecovery.expired(7000,-1)); // reconnect discards previous expiry
        yes(NoticeRecovery.holdTrack(200,5100,"A",null,"Unavailable",0));
        yes(NoticeRecovery.holdTrack(200,5100,"A","B","Buffering",0));
        yes(NoticeRecovery.holdTrack(200,5100,"A","A","Playing",playing)); // stale old track
        yes(!NoticeRecovery.holdTrack(201,5100,"A","B","Playing",playing)); // new track
        yes(!NoticeRecovery.holdTrack(751,5100,"A","A","Playing",playing)); // previous restarts same track
        yes(!NoticeRecovery.holdTrack(5100,5100,"A",null,"Unavailable",0)); // real empty/timeout
        g.install("C",playing|PcNoticeGate.SEEK);int drag=g.revision();
        yes(g.begin("next",drag)&&g.buttons()==(playing|PcNoticeGate.SEEK));
        g.settle();g.install("D",playing);
        yes(!g.begin("seek",drag)&&!g.begin("seek",g.revision()));
        yes(NoticeRecovery.freeze(new PcNoticeTimeline("Playing",3200,10000,1,0,10000,100),500)==3600);
        yes(NoticeRecovery.freeze(new PcNoticeTimeline("Paused",3200,10000,1,0,10000,100),500)==3200);
        NoticeSourceBinding binding=new NoticeSourceBinding();
        yes(!binding.confirm(true,"app-session-a"));
        yes(!binding.confirm(true,"app-session-a")); // ordinary track change same source
        yes(!binding.confirm(false,null)); // old pinned Player disappeared
        g.install("late-track",playing|PcNoticeGate.SEEK);int oldBinding=g.revision();
        yes(binding.confirm(true,"app-session-b")); // rebound explicit source
        g.invalidate();g.install("new-track",playing|PcNoticeGate.SEEK);
        yes(!g.begin("seek",oldBinding)&&!g.begin("next",oldBinding)); // no old notification action
        yes(!binding.confirm(true,"app-session-b"));
        yes(!binding.confirm(false,null));
        yes(!binding.confirm(true,"app-session-b")); // reconnect same source keeps token
        yes(binding.confirm(true,null)); // authenticated downgrade to old bridge starts fresh token
        yes(!binding.confirm(true,null)); // ordinary legacy updates keep token
        yes(binding.confirm(true,"app-session-c"));
        yes(!new NoticeSourceBinding().confirm(true,"app-session-c")); // new service, no stale controller
        System.out.println("41 background PC notification state checks passed");
    }
}
