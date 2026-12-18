package dev.ruve.media;
public final class CoverHistoryTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        CoverHistory c=new CoverHistory();
        for(int i=0;i<21;i++)c.record("t"+i,"a"+i,"Track "+i,new byte[100]);
        check(c.size()==20);check(c.find("t0","a0")==null);check(c.find("t1","a1").length==100);
        check(c.find("t1","a2")==null);check(c.find("t2","a1")==null);
        for(int i=0;i<10;i++)c.record("big"+i,"cover","big",new byte[250000]);
        check(c.bytes()<=2000000);check(c.find("big9","cover").length==250000);
        c.record("too big","cover","bad",new byte[250001]);check(c.find("too big","cover")==null);
        c.clear();check(c.size()==0&&c.bytes()==0);
        c.remember("untitled","", "Track without artwork");check(c.size()==1&&c.bytes()==0&&c.find("untitled","")==null);
        check(CoverHistory.swipe(-40,4,35)==-1);check(CoverHistory.swipe(50,-3,35)==1);
        check(CoverHistory.swipe(4,80,35)==0);check(CoverHistory.swipe(-55,-55,35)==0);
        check(CoverHistory.swipe(10,0,35)==0);
        CoverTransition state=new CoverTransition();
        state.start("A",100);check(state.confirm("A",500)==CoverTransition.WAIT);
        check(state.confirm("C",600)==CoverTransition.NEXT);
        check(state.confirm("D",700)==CoverTransition.NORMAL);
        state.start("B",100);check(state.confirm("B",2010)==CoverTransition.NORMAL);
        state.start("X",200);state.clear();check(state.confirm("X",210)==CoverTransition.NORMAL);
        check(CoverTransition.matches(2,2,"C","C","track","track"));
        check(!CoverTransition.matches(1,2,"C","C","track","track"));
        check(!CoverTransition.matches(2,2,"C","C","old","current"));
        check(!CoverTransition.matches(2,2,"C","D","track","track"));
        System.out.println("24 cover cache/gesture/transition checks passed");
    }
}
