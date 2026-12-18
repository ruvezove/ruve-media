package dev.ruve.media;
final class ViewportRules {
    static final int DEVICE_SECTION_GAP=24, ACTION_GAP=12;
    static boolean stack(int width,float scale){return width<382||scale>=1.6f||scale>=1.25f&&width<580;}
    static boolean wide(int width,int height,float scale){return width>=640&&width>=height*1.15f&&scale<=1.4f;}
    static int cover(int width,int height,float scale){
        int max=scale>=1.7f?156:212;
        return Math.max(72,Math.min(max,Math.min(Math.max(0,width-40),Math.round(height*.36f))));
    }
    static int sheetHeight(int offered,int display,float density){
        int cap=Math.round(display*(display/Math.max(1f,density)<400?.96f:.86f));
        return Math.max(0,offered<0?cap:Math.min(offered,cap));
    }
    static int bottomInset(int bars,int ime){return Math.max(bars,ime);}
}
