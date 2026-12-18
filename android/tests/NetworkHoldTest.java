package dev.ruve.media;
public final class NetworkHoldTest {
    static void yes(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        NetworkHold h=new NetworkHold();
        int first=h.fail(1000,false);
        yes(h.lost()&&!h.cleared()&&h.delay(1000)==5000);
        yes(!h.expire(first,5999));
        yes(h.fail(3000,false)==first&&h.delay(3000)==3000);
        yes(h.expire(first,6000)&&h.cleared());
        h.recover();yes(!h.lost()&&!h.cleared());
        int second=h.fail(7000,false);h.recover();
        yes(!h.expire(second,12000));
        int third=h.fail(8000,false);yes(!h.expire(second,12000));
        yes(h.fail(8010,true)==third&&h.expire(third,8010));
        h.recover();yes(!h.expire(third,14000));
        System.out.println("9 network grace checks passed");
    }
}
