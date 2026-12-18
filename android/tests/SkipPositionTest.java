package dev.ruve.media;
public final class SkipPositionTest {
    static void yes(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args){
        SkipPosition s=new SkipPosition();
        s.start("first",42000,100);
        yes(s.pending());s.observe("first",42020,101);yes(s.pending());
        s.observe("other-poll-before-ack",8400,102);yes(s.pending());
        s.ack(380);s.observe("first",42330,390);yes(s.pending());
        s.observe("second",620,400);yes(!s.pending());
        s.start("second",7800,500);s.ack(550);
        s.observe("second",260,560);yes(!s.pending()); // previous-to-restart
        s.start("second",0,600);s.ack(620);s.observe("second",0,700);yes(s.pending());
        yes(!s.expire(2319));yes(s.expire(2320));yes(!s.pending());
        s.start("second",3400,2500);s.clear();yes(!s.pending()); // reject, stop, pause or seek reset
        s.start("second",9090,3000);s.start("third",2220,3100);s.ack(3110);
        s.observe("third",2300,3140);yes(s.pending()); // rapid next followed by previous
        s.observe("second",120,3200);yes(!s.pending());
        s.start("second",122,3300);yes(s.expire(8500)); // transport did not acknowledge
        s.start("second",2000,9000);s.ack(9010);s.observe(null,-1,9020);yes(!s.pending());
        System.out.println("15 skip position checks passed");
    }
}
