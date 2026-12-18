package dev.ruve.media;
public final class MediaSyncTest {
    private static void equal(int expected,int actual){
        if(expected!=actual)throw new AssertionError(expected+" != "+actual);
    }
    public static void main(String[] args){
        equal(2000,MediaSync.predicted(1000,5000,1,1000));
        equal(2500,MediaSync.predicted(1000,5000,1,9999));
        equal(5000,MediaSync.predicted(4900,5000,1,1000));
        equal(1000,MediaSync.predicted(1000,5000,0,1000));
        equal(1000,MediaSync.predicted(1000,5000,Double.NaN,1000));
        equal(1000,MediaSync.predicted(1000,5000,1,-350));
        System.out.println("6 timeline prediction checks passed");
    }
}
