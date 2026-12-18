package dev.ruve.media;
import org.json.JSONObject;
import java.util.regex.Pattern;
record YasbWire(boolean available,boolean power,String revision){
    private static final Pattern REV=Pattern.compile("[a-f0-9]{32}");
    static boolean revision(String value){return value!=null&&REV.matcher(value).matches();}
    static YasbWire unavailable(){return new YasbWire(false,false,"");}
    static YasbWire parse(JSONObject reply){
        if(reply==null||!Boolean.TRUE.equals(reply.opt("supported"))||!Boolean.TRUE.equals(reply.opt("available")))
            return unavailable();
        Object p=reply.opt("powerCarouselEnabled");String r=reply.optString("revision","");
        if(!(p instanceof Boolean)||!revision(r))return unavailable();
        return new YasbWire(true,(Boolean)p,r);
    }
}
