package android.os;
/** JVM stand-in for the monotonic Android clock; not shipped in the APK. */
public final class SystemClock {
    public static long elapsedRealtime(){return System.nanoTime()/1_000_000;}
}
