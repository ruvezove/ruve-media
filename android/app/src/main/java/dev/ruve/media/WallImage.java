package dev.ruve.media;

import java.security.MessageDigest;
import java.util.regex.Pattern;

final class WallImage {
    static final int WIRE_LIMIT=160*1024, MAX_EDGE=720, BLUR_EDGE=96;
    private static final Pattern TAG=Pattern.compile("\\\"[a-fA-F0-9]{64}\\\"");
    private WallImage(){}
    static boolean tag(String value){return value!=null&&TAG.matcher(value).matches();}
    static boolean dimensions(int width,int height){return width>0&&height>0&&width<=MAX_EDGE&&height<=MAX_EDGE;}
    static boolean matches(String tag,byte[] bytes)throws Exception{
        if(!tag(tag)||bytes==null||bytes.length<4||bytes.length>WIRE_LIMIT||
           (bytes[0]&255)!=255||(bytes[1]&255)!=216||(bytes[2]&255)!=255)return false;
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(bytes);
        byte[] expected=new byte[32];
        for(int i=0;i<32;i++)expected[i]=(byte)Integer.parseInt(tag.substring(1+2*i,3+2*i),16);
        return MessageDigest.isEqual(expected,hash);
    }
    static void blur(int[] in,int[] tmp,int width,int height){
        pass(in,tmp,width,height,true);
        pass(tmp,in,width,height,false);
        pass(in,tmp,width,height,true);
        pass(tmp,in,width,height,false);
    }
    private static void pass(int[] in,int[] out,int w,int h,boolean across){
        final int radius=4,n=radius*2+1;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int r=0,g=0,b=0;
            for(int d=-radius;d<=radius;d++){
                int c=in[Math.max(0,Math.min(h-1,y+(across?0:d)))*w+Math.max(0,Math.min(w-1,x+(across?d:0)))];
                r+=(c>>>16)&255;g+=(c>>>8)&255;b+=c&255;
            }
            out[y*w+x]=0xff000000|((r/n)<<16)|((g/n)<<8)|(b/n);
        }
    }
}
