package dev.ruve.media;
public final class NoticePollPolicyTest {
    static void yes(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        yes(!NoticePollPolicy.useShared(false,200,300,false));
        yes(!NoticePollPolicy.useShared(true,-1,300,false));
        yes(!NoticePollPolicy.useShared(true,200,300,true));
        yes(NoticePollPolicy.useShared(true,200,2900,false));
        yes(!NoticePollPolicy.useShared(true,200,2901,false));
        yes(!NoticePollPolicy.valid(100,102,104,100));
        yes(!NoticePollPolicy.valid(103,102,102,100));
        yes(!NoticePollPolicy.valid(103,102,104,105));
        yes(NoticePollPolicy.valid(103,102,104,100));
        int duplicate=0;
        for(int now=0;now<=12000;now+=250){
            long lastMain=(now/1100L)*1100L;
            if(!NoticePollPolicy.useShared(true,lastMain,now,false))duplicate++;
        }
        yes(duplicate==0);
        System.out.println("10 foreground/notification shared-snapshot checks passed (simulated clock)");
    }
}
