package dev.ruve.media;

import java.util.LinkedHashSet;

final class FindPhonePolicy {
    static final long RING_MS=20_000, COOLDOWN_MS=60_000, COMMAND_WINDOW_MS=5_000;
    private String run;
    private long deadline,nextAllowed;
    private final LinkedHashSet<String> seen=new LinkedHashSet<>();
    enum Action { NONE, START, STOP }
    Action activate(String profile,String run){
        boolean stop=deadline!=0;

        this.run=run;deadline=0;seen.clear();
        return stop?Action.STOP:Action.NONE;
    }
    Action receive(String run,String id,String action,long requestElapsed,long now,boolean audible){
        if(this.run==null||!this.run.equals(run)||id==null||!id.matches("[0-9a-f]{32}")||
            requestElapsed>now||now-requestElapsed>COMMAND_WINDOW_MS||seen.contains(id)||
            !("find-phone".equals(action)||"find-phone-stop".equals(action)))return Action.NONE;
        if(seen.size()==64)seen.remove(seen.iterator().next());
        seen.add(id);
        if("find-phone-stop".equals(action))return stop();
        if(!audible||deadline!=0||now<nextAllowed)return Action.NONE;
        deadline=now+RING_MS;nextAllowed=now+COOLDOWN_MS;return Action.START;
    }
    Action stop(){if(deadline==0)return Action.NONE;deadline=0;return Action.STOP;}
    Action timeout(long now,boolean audible){return deadline!=0&&(!audible||now>=deadline)?stop():Action.NONE;}
    boolean ringing(){return deadline!=0;}
    static boolean canForceLock(boolean feature,boolean separateOptIn,boolean activeAdmin,boolean explicitConfirmed){
        return feature&&separateOptIn&&activeAdmin&&explicitConfirmed;
    }
}

