package dev.ruve.media;
import java.util.Objects;

/** Lifetime of one enabled Android notification service for one paired route. */
final class NoticeSourceBinding {
    private boolean hasPlayable;
    private String last;
    boolean confirm(boolean playable,String source){
        if(!playable)return false; // keep anchor across empty or temporarily unreachable reports
        boolean replaced=hasPlayable&&!Objects.equals(last,source);
        last=source;hasPlayable=true;
        return replaced;
    }
}
