package dev.ruve.media;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** UI-only, memory-only. A late response never applies across opt-out, reconnect identity or lifecycle. */
final class WallpaperLayer {
    private final MusicSurface view;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private Connection peer;
    private String tag;
    private String status="idle";
    String status(){return status;}
    private long nextRequest;
    private volatile int generation;
    private boolean fetching;
    private Future<?> task;

    WallpaperLayer(MusicSurface view){this.view=view;}
    void clear(){
        status="idle";
        if(peer==null&&tag==null&&!fetching)return;
        generation++;peer=null;tag=null;nextRequest=0;fetching=false;
        if(task!=null){task.cancel(true);task=null;}
        view.setWallpaper(null,false);
    }
    void close(){clear();io.shutdownNow();main.removeCallbacksAndMessages(null);}
    void update(Connection current,boolean consent){
        if(current==null||!consent){clear();return;}
        if(peer!=current){clear();peer=current;}
        long now=SystemClock.elapsedRealtime();
        if(fetching||now<nextRequest)return;
        int ticket=generation;String existing=tag;
        if(tag==null)status="loading";
        fetching=true;nextRequest=now+(current.bluetooth==null?30_000:60_000);
        task=io.submit(()->{
            Bitmap image=null;String revision=null;boolean retain=false;boolean deferred=false;String nextStatus="error";
            try{
                if(generation!=ticket)return;
                Connection.WallpaperReply reply=current.wallpaper(existing);
                if(reply==null){deferred=true;retain=true;}
                else if(reply.status==304){retain=true;nextStatus="ready";}
                else if(reply.status==200){image=decode(reply.bytes);revision=reply.tag;if(image!=null)nextStatus="ready";}
                else if(reply.status==404||reply.status==204)nextStatus="missing";
            }catch(Exception ignored){}
            final Bitmap result=image;
            final String responseTag=revision,outcome=nextStatus;
            final boolean keep=retain,retrySoon=deferred;
            main.post(()->{
                if(generation!=ticket||peer!=current){if(result!=null)result.recycle();return;}
                fetching=false;task=null;
                if(!retrySoon)status=outcome;
                if(retrySoon)nextRequest=SystemClock.elapsedRealtime()+6000;
                if(!keep){tag=result==null?null:responseTag;view.setWallpaper(result,result!=null);}
            });
        });
    }
    private static Bitmap decode(byte[] bytes){
        if(bytes==null||bytes.length>WallImage.WIRE_LIMIT)return null;
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        if(!WallImage.dimensions(o.outWidth,o.outHeight))return null;
        int full=Math.max(o.outWidth,o.outHeight),sample=1;
        while(full/(sample*2)>=WallImage.BLUR_EDGE)sample*=2;
        o.inJustDecodeBounds=false;o.inSampleSize=sample;
        Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        if(bitmap==null)return null;
        try{return softBitmap(bitmap);}finally{bitmap.recycle();}
    }
    static Bitmap softBitmap(Bitmap source){
        int full=Math.max(source.getWidth(),source.getHeight());
        int w=Math.max(1,Math.round(source.getWidth()*WallImage.BLUR_EDGE/(float)full));
        int h=Math.max(1,Math.round(source.getHeight()*WallImage.BLUR_EDGE/(float)full));
        Bitmap down=Bitmap.createScaledBitmap(source,w,h,true);
        int[] px=new int[w*h];
        try{down.getPixels(px,0,w,0,0,w,h);}finally{if(down!=source)down.recycle();}
        WallImage.blur(px,new int[px.length],w,h);
        return Bitmap.createBitmap(px,w,h,Bitmap.Config.ARGB_8888);
    }
}
