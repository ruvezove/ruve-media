package dev.ruve.media;

final class NoticePollPolicy {
    static final long FRESH=2700;
    static boolean useShared(boolean foreground,long sharedAt,long now,boolean force){
        return foreground&&!force&&sharedAt>=0&&now>=sharedAt&&now-sharedAt<=FRESH;
    }
    static boolean valid(long requested,long lastCommand,long received,long delivered){
        return requested>=lastCommand&&received>=requested&&received>=delivered;
    }
}
