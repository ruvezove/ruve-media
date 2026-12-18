package dev.ruve.media;

import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public final class QrCodecTest {
    static int checks;
    static void check(boolean okay,String title){if(!okay)throw new AssertionError(title);System.out.println("PASS "+title);checks++;}
    static String pair(String host,String scope,int prefix){
        String json="{\"host\":\""+host+"\",\"pin\":\""+
            "AB".repeat(32)+"\",\"code\":\""+"g".repeat(32)+"\",\"port\":47761,\"scope\":\""+scope+"\",\"prefix\":"+prefix+",\"exp\":1996000000}";
        return "RM1."+Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
    static void refuse(String text,String label)throws Exception{
        boolean failed=false;try{PairCode.parse(text);}catch(IOException expected){failed=true;}
        check(failed,label);
    }
    public static void main(String[] args)throws Exception{
        BufferedImage png=ImageIO.read(new File(args[0]));
        int w=png.getWidth(),h=png.getHeight();
        int[] pixels=png.getRGB(0,0,w,h,null,0,w);
        PairCode actual=PairCode.parse(QrCodec.fromPixels(pixels,w,h));
        check(actual.host.equals("192.168.42.20")&&actual.prefix==24&&actual.pin.length()==64,"actual Windows-generated PNG decoded");
        byte[] rotated=new byte[w*h];
        for(int y=0;y<h;y++)for(int x=0;x<w;x++)rotated[x*h+h-1-y]=(byte)(pixels[y*w+x]&0xff);
        PairCode rotation=PairCode.parse(QrCodec.fromLuma(rotated,h,w));
        check(rotation.host.equals(actual.host)&&rotation.secret.equals(actual.secret),"90-degree camera-style luminance frame decoded");
        String input=pair("100.77.22.3","tailscale",10);
        BitMatrix bits=new QRCodeWriter().encode(input,BarcodeFormat.QR_CODE,480,480);
        byte[] yuv=new byte[480*480*3/2];
        for(int y=0;y<480;y++)for(int x=0;x<480;x++)yuv[y*480+x]=(byte)(bits.get(x,y)?255:0);
        check(input.equals(QrCodec.fromLuma(yuv,480,480)),"inverted Tailscale QR from a local frame");
        check(PairCode.parse(input).label().equals("Tailscale"),"private Tailscale address classified");
        check(PairCode.sameSubnet("192.168.42.20","192.168.42.99",24)&&!PairCode.sameSubnet("192.168.42.20","192.168.80.7",24),"LAN subnet diagnostics");
        check(!PairCode.expired(actual.expires,actual.expires-1)&&PairCode.expired(actual.expires,actual.expires),"deadline crossing detected");
        refuse(pair("8.8.8.8","lan",24),"foreign public destination refused");
        refuse(pair("192.168.42.20","tailscale",10),"LAN address cannot pretend to be Tailscale");
        refuse(pair("100.70.42.20","lan",24),"Tailscale address cannot pretend to be LAN");
        refuse("https://example.invalid","foreign QR never interpreted as link or address");
        refuse("RM1.@@","corrupt code refused");
        refuse(pair("127.0.0.1","lan",24),"loopback QR refused in production");
        check(QrCodec.fromLuma(new byte[10],200,200)==null,"truncated camera frame refused");
        System.out.println(checks+" QR/address checks passed.");
    }
}
