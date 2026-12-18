package dev.ruve.media;

final class PcNoticeGate {
    static final int PREVIOUS=1,PLAY=2,PAUSE=4,NEXT=8,SEEK=16;
    private String track;
    private int buttons,revision;
    private boolean busy;
    static boolean mayStart(boolean explicit,boolean notices,boolean bluetooth,boolean bluetoothAccess){
        return explicit&&notices&&(!bluetooth||bluetoothAccess);
    }
    static boolean retry(long now,long first,long limit){return now-first<limit;}
    static int bit(String command){
        if(command==null)return 0;
        switch(command){
            case "previous":return PREVIOUS; case "play":return PLAY; case "pause":return PAUSE; case "next":return NEXT; case "seek":return SEEK; default:return 0;
        }
    }
    static int controls(String playback,boolean previous,boolean next,boolean play,boolean pause){
        if(!("Playing".equals(playback)||"Paused".equals(playback)||"Stopped".equals(playback)))return 0;
        int result=(previous?PREVIOUS:0)|(next?NEXT:0);
        if("Playing".equals(playback)){if(pause)result|=PAUSE;}
        else if(play)result|=PLAY;
        return result;
    }
    void install(String track,int buttons){
        if(!java.util.Objects.equals(this.track,track)||this.buttons!=buttons)revision++;
        this.track=track;this.buttons=track==null?0:buttons;
    }
    int revision(){return revision;}
    int buttons(){return buttons;}
    void settle(){if(busy)revision++;busy=false;}
    void invalidate(){revision++;}
    String track(){return track;}
    boolean busy(){return busy;}
    boolean begin(String command,int stamp){
        if(busy||track==null||stamp!=revision||(buttons&bit(command))==0)return false;
        busy=true;revision++;return true;
    }
    void complete(){busy=false;install(null,0);}
}
