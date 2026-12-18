package dev.ruve.media;
public final class ViewportRulesTest {
    static void yes(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        for(float font:new float[]{1f,2f}){
            yes(ViewportRules.stack(320,font));
            yes(ViewportRules.cover(320,568,font)<=212);
            yes(ViewportRules.cover(390,700,font)<=212);
            yes(ViewportRules.cover(640,320,font)<=116);
            yes(ViewportRules.sheetHeight(188,320,1)<=188);
            yes(ViewportRules.sheetHeight(376,640,2)<=376);
        }
        yes(ViewportRules.cover(320,568,2)<=156);
        yes(!ViewportRules.stack(390,1)&&ViewportRules.stack(390,2));
        yes(ViewportRules.wide(640,320,1)&&!ViewportRules.wide(640,320,2));
        yes(ViewportRules.sheetHeight(100,568,1)==100);
        yes(ViewportRules.sheetHeight(-1,320,1)*2==ViewportRules.sheetHeight(-1,640,2)+1||
            Math.abs(ViewportRules.sheetHeight(-1,320,1)*2-ViewportRules.sheetHeight(-1,640,2))<=1);
        yes(ViewportRules.bottomInset(24,220)==220);
        yes(ViewportRules.bottomInset(48,0)==48);
        yes(ViewportRules.sheetHeight(0,640,2)==0);
        System.out.println("20 viewport/insets rule checks passed (no physical rendering)");
    }
}
