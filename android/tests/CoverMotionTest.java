package dev.ruve.media;
public final class CoverMotionTest{
    static void yes(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        yes(CoverMotion.drag(-32,200)==-32);
        yes(CoverMotion.drag(50,200)==50);
        yes(Math.abs(CoverMotion.drag(320,200)-188)<.001f);
        yes(CoverMotion.outgoing(-1,200)==-200);
        yes(CoverMotion.incoming(-1,false,200)==200);
        yes(CoverMotion.incoming(1,false,200)==-200);
        yes(CoverMotion.incoming(-1,true,200)==-200);
        yes(CoverMotion.incoming(1,true,200)==200);
        yes(CoverMotion.mix(200,0,.5f)==100);
        yes(CoverMotion.mix(200,0,1)==0);
        CoverHistory h=new CoverHistory();
        h.remember("A","a","Первый");h.remember("B","b","Второй");
        yes(h.recent().isEmpty());
        h.heard("A");yes(h.recent().size()==1&&h.recent().get(0).title.equals("Первый"));
        h.heard("B");h.record("B","b","Второй",new byte[]{42});
        yes(h.recent().size()==2&&h.recent().get(0).data.length==1);
        h.heard("A");yes(h.recent().get(0).title.equals("Первый"));
        h.clear();yes(h.recent().isEmpty());
        System.out.println("15 cover motion/history checks passed");
    }
}
