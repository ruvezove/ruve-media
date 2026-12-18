package dev.ruve.media;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.json.JSONObject;

final class TransferWire {
    static final long MAX_FILE=64L*1024*1024,BT_FILE=4L*1024*1024;
    static final int MAX_TEXT=32768;
    private static final Pattern ID=Pattern.compile("[a-f0-9]{32}"),SHA=Pattern.compile("[a-f0-9]{64}");
    private static final Pattern RESERVED=Pattern.compile("(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?",Pattern.CASE_INSENSITIVE);
    static boolean id(String v){return v!=null&&ID.matcher(v).matches();}
    static boolean sha(String v){return v!=null&&SHA.matcher(v).matches();}
    static long cap(long advertised,boolean bluetooth){return advertised>0?Math.min(advertised,bluetooth?BT_FILE:MAX_FILE):0;}
    static boolean text(String text){
        if(text==null||text.isEmpty()||text.length()>MAX_TEXT)return false;
        if(text.codePoints().anyMatch(c->(Character.isISOControl(c)&&c!='\t'&&c!='\n'&&c!='\r')||c==0x202E||c==0x202D||c>=0x2066&&c<=0x2069))return false;
        try{return StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text)).remaining()<=MAX_TEXT;}
        catch(Exception ignore){return false;}
    }
    static boolean name(String name){
        if(name==null||name.isBlank()||!name.equals(name.trim())||name.length()>120||name.endsWith(".")||RESERVED.matcher(name).matches())return false;
        if(name.codePoints().anyMatch(c->Character.isISOControl(c)||Character.getType(c)==Character.FORMAT||c>=0xD800&&c<=0xDFFF||"<>:\"/\\|?*".indexOf(c)>=0))return false;
        return !name.equals(".")&&!name.equals("..")&&name.getBytes(StandardCharsets.UTF_8).length<=200;
    }
    record Offer(String id,String name,long size,String sha256,String status){
        static Offer parse(JSONObject o,long cap,boolean statusRequired){
            if(o==null)return null;
            String id=o.optString("id",""),name=o.optString("name",""),sha=o.optString("sha256",""),state=o.optString("status","");
            Object number=o.opt("size");
            if(!(number instanceof Integer||number instanceof Long))return null;
            long size=((Number)number).longValue();
            if(!TransferWire.id(id)||!TransferWire.name(name)||!TransferWire.sha(sha)||cap<=0||size<0||size>cap)return null;
            if(statusRequired&&!switch(state){case "waiting","accepted","transferring","completed","rejected","cancelled"->true;default->false;})return null;
            return new Offer(id,name,size,sha,state);
        }
    }
    static byte[] digest(String s){
        byte[] b=new byte[32];for(int i=0;i<32;i++){b[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16);}return b;
    }
    static String hex(byte[] b){
        var out=new StringBuilder(b.length*2);
        for(byte x:b){out.append("0123456789abcdef".charAt((x&255)>>>4));out.append("0123456789abcdef".charAt(x&15));}
        return out.toString();
    }
    static String decode(byte[] b)throws java.io.IOException{
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();}
        catch(Exception bad){throw new java.io.IOException("Некорректный ответ ПК.");}
    }
}
