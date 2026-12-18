package dev.ruve.media;

import java.util.LinkedHashMap;

final class CoverHistory {
    static final int LIMIT=20, MAX_BYTES=2_000_000, MAX_ITEM=250_000;
    private final LinkedHashMap<String,Entry> entries=new LinkedHashMap<>(24,.75f,true);
    private int total;
    private long lastSequence;
    static final class Entry{
        final String track,id,title;final byte[] data;
        long heard;
        Entry(String track,String id,String title,byte[] data){
            this.track=track;
            this.id=id;this.title=title==null?"":title.substring(0,Math.min(256,title.length()));this.data=data;
        }
    }
    void remember(String track,String id,String title){
        if(track==null)return;
        Entry entry=entries.get(track);
        if(entry!=null&&java.util.Objects.equals(entry.id,id))return;
        put(track,new Entry(track,id,title,null));
    }
    void record(String track,String id,String title,byte[] data){
        if(track==null||id==null||data==null||data.length==0||data.length>MAX_ITEM)return;
        put(track,new Entry(track,id,title,data));
    }
    private void put(String track,Entry entry){
        Entry previous=entries.put(track,entry);
        if(previous!=null)entry.heard=previous.heard;
        total+=sizeOf(entry)-sizeOf(previous);
        while(entries.size()>LIMIT||total>MAX_BYTES){
            evictOldest();
        }
    }
    private void evictOldest(){
        java.util.Iterator<Entry> first=entries.values().iterator();
        total-=sizeOf(first.next());first.remove();
    }
    private static int sizeOf(Entry entry){return entry==null||entry.data==null?0:entry.data.length;}
    byte[] find(String track,String id){
        Entry entry=entries.get(track);
        return entry!=null&&java.util.Objects.equals(entry.id,id)?entry.data:null;
    }
    void heard(String track){
        Entry entry=entries.get(track);
        if(entry!=null&&entry.heard!=lastSequence)entry.heard=++lastSequence;
        else if(entry!=null&&entry.heard==0)entry.heard=++lastSequence;
    }
    java.util.List<Entry> recent(){
        java.util.List<Entry> rows=new java.util.ArrayList<>();
        for(Entry entry:entries.values())if(entry.heard>0)rows.add(entry);
        rows.sort((left,right)->Long.compare(right.heard,left.heard));
        return rows;
    }
    void clear(){entries.clear();total=0;lastSequence=0;}
    int size(){return entries.size();}
    int bytes(){return total;}
    static int swipe(float dx,float dy,float minimum){
        return Math.abs(dx)>=minimum&&Math.abs(dx)>=1.4f*Math.abs(dy)?(dx<0?-1:1):0;
    }
}
