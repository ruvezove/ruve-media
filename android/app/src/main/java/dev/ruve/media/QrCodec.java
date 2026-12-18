package dev.ruve.media;

import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.EnumMap;
import java.util.Map;

final class QrCodec {
    private static final Map<DecodeHintType,Object> HINTS=new EnumMap<>(DecodeHintType.class);
    static{HINTS.put(DecodeHintType.TRY_HARDER,Boolean.TRUE);}
    private QrCodec(){}
    static String fromLuma(byte[] y,int w,int h){
        if(y==null||w<8||h<8||((long)w*h)>4_000_000||y.length<(long)w*h)return null;
        return decode(new PlanarYUVLuminanceSource(y,w,h,0,0,w,h,false));
    }
    static String fromPixels(int[] pixels,int w,int h){
        if(pixels==null||w<8||h<8||((long)w*h)>4_000_000||pixels.length<(long)w*h)return null;
        return decode(new RGBLuminanceSource(w,h,pixels));
    }
    private static String decode(LuminanceSource image){
        for(int i=0;i<2;i++){
            try{
                LuminanceSource data=i==0?image:image.invert();
                String text=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(data)),HINTS).getText();
                return text!=null&&text.length()<=516?text:null;
            }catch(ReaderException ignored){}
        }
        return null;
    }
}
