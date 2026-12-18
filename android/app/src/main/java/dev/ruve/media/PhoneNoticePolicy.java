package dev.ruve.media;

import java.util.regex.Pattern;

/** Classification only. No notification payload/content crosses this boundary. */
final class PhoneNoticePolicy {
    static final long MAX_AGE_MS=3500;
    private static final Pattern DENIED=Pattern.compile("(?i)(^android$|^com\\.android\\.|^com\\.google\\.android\\.(gms|gsf)(\\.|$)|authenticat|bank|finance|wallet|password|otp|security|health)");
    static boolean eligibleApp(String pkg,boolean system,boolean own){
        return pkg!=null&&!pkg.trim().isEmpty()&&!system&&!own&&!DENIED.matcher(pkg).find();
    }
    static boolean eligibleEvent(boolean foreground,boolean permission,boolean unlocked,boolean sameUser,boolean allowed,
                                 boolean publicVisibility,boolean ongoing,boolean grouped,String category){
        return foreground&&permission&&unlocked&&sameUser&&allowed&&publicVisibility&&!ongoing&&!grouped&&
             ("msg".equals(category)||"email".equals(category)||"event".equals(category)||"reminder".equals(category));
    }
    static String alias(String raw){
        if(raw==null)return "";
        String v=raw.replaceAll("[^\\p{L}\\p{M}0-9 ._+()&-]"," ").replaceAll(" +"," ").trim();
        return v.length()<=64?v:v.substring(0,Character.isHighSurrogate(v.charAt(63))?63:64).trim();
    }
}
