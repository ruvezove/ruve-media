package dev.ruve.media;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

// Created and used only on the UI thread. Updating a thumbnail preserves the row and scroll position.
final class RecentArtRows<T> {
    private final Map<String,T> rows=new HashMap<>();
    void watch(String track,T view){rows.put(track,view);}
    boolean update(String track,String receivedId,String approvedId,byte[] verified,BiConsumer<T,byte[]> apply){
        if(receivedId==null||!receivedId.equals(approvedId)||verified==null)return false;
        T target=rows.get(track);
        if(target==null)return false;
        apply.accept(target,verified);return true;
    }
    void close(){rows.clear();}
}
