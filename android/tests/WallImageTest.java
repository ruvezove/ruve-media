package dev.ruve.media;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import javax.imageio.ImageIO;

public final class WallImageTest {
    private static int checks;
    private static void yes(boolean ok){checks++;if(!ok)throw new AssertionError("check "+checks);}
    public static void main(String[] args)throws Exception{
        BufferedImage fixture=new BufferedImage(44,28,BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png=new ByteArrayOutputStream(),jpeg=new ByteArrayOutputStream();
        ImageIO.write(fixture,"png",png);ImageIO.write(fixture,"jpeg",jpeg);
        byte[] bytes=jpeg.toByteArray();
        StringBuilder tag=new StringBuilder("\"");
        for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))tag.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        tag.append('"');
        yes(WallImage.matches(tag.toString(),bytes));
        yes(!WallImage.matches(tag.toString(),png.toByteArray()));
        yes(!WallImage.matches(tag.toString(),new byte[WallImage.WIRE_LIMIT+1]));
        yes(!WallImage.matches(null,bytes));yes(!WallImage.tag("../../picture.jpg"));yes(!WallImage.tag("W/"+tag));
        yes(WallImage.dimensions(44,28));yes(WallImage.dimensions(720,1));yes(!WallImage.dimensions(721,1));
        yes(!WallImage.dimensions(0,20));yes(!WallImage.dimensions(Integer.MAX_VALUE,20));
        bytes[bytes.length-1]^=1;yes(!WallImage.matches(tag.toString(),bytes));
        int[] px=new int[25];java.util.Arrays.fill(px,0xff102030);
        WallImage.blur(px,new int[25],5,5);yes(px[4]==0xff102030&&px[12]==px[0]);
        px[12]=0xffffffff;WallImage.blur(px,new int[25],5,5);
        yes(px[12]!=0xffffffff&&px[0]!=0xff102030&&px[4]==px[20]);
        System.out.println(checks+" wallpaper digest/bounds/blur checks passed");
    }
}

