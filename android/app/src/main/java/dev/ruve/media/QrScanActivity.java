package dev.ruve.media;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.*;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public final class QrScanActivity extends Activity implements SurfaceHolder.Callback {
    private final ExecutorService scanner=Executors.newSingleThreadExecutor();
    private final AtomicBoolean decodeInProgress=new AtomicBoolean();
    private volatile boolean resumed;
    private volatile int generation;
    private TextView hint;
    private SurfaceView preview;
    private Camera camera;
    private long last;
    private boolean surfaceReady;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){finish();return;}
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        hint=new TextView(this);hint.setText("Наведи камеру на QR, показанный Ruve Media на ПК.");hint.setTextSize(16);
        int p=(int)(16*getResources().getDisplayMetrics().density);
        hint.setPadding(p,p,p,p);layout.addView(hint);
        preview=new SurfaceView(this);layout.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
        Button stop=new Button(this);stop.setText("Отмена");stop.setOnClickListener(v->finish());layout.addView(stop);
        setContentView(layout);
        preview.getHolder().addCallback(this);
        if(android.os.Build.VERSION.SDK_INT>=35)layout.setOnApplyWindowInsetsListener((v,in)->{
            android.graphics.Insets i=in.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout());
            v.setPadding(i.left,i.top,i.right,i.bottom);return in;
        });
    }
    @Override protected void onResume(){super.onResume();resumed=true;open();}
    @Override protected void onPause(){resumed=false;generation++;closeCamera();super.onPause();}
    @Override protected void onDestroy(){scanner.shutdownNow();super.onDestroy();}
    @Override public void surfaceCreated(SurfaceHolder h){surfaceReady=true;open();}
    @Override public void surfaceChanged(SurfaceHolder h,int fmt,int w,int h2){surfaceReady=true;open();}
    @Override public void surfaceDestroyed(SurfaceHolder h){surfaceReady=false;generation++;closeCamera();}
    private void open(){
        if(!resumed||!surfaceReady||camera!=null)return;
        try{
            int rear=-1;Camera.CameraInfo info=new Camera.CameraInfo();
            for(int i=0;i<Camera.getNumberOfCameras();i++){
                Camera.getCameraInfo(i,info);
                if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){rear=i;break;}
            }
            if(rear<0){hint.setText("Нет задней камеры. Можно прочитать QR с изображения или вставить код.");return;}
            camera=Camera.open(rear);
            Camera.Parameters p=camera.getParameters();
            Camera.Size target=p.getPreviewSize();
            if(p.getSupportedPreviewSizes()!=null){
                Camera.Size minimum=null,prefer=null;
                for(Camera.Size x:p.getSupportedPreviewSizes()){
                    int area=x.width*x.height;
                    if(minimum==null||area<minimum.width*minimum.height)minimum=x;
                    if(area<=1_000_000&&(prefer==null||area>prefer.width*prefer.height))prefer=x;
                }
                if(prefer!=null)target=prefer;
                else if(minimum!=null)target=minimum;
            }
            if(target.width*target.height>4_000_000){closeCamera();hint.setText("Размер кадра камеры не поддерживается. Используй QR с изображения.");return;}
            List<Integer> formats=p.getSupportedPreviewFormats();
            if(formats==null||!formats.contains(ImageFormat.NV21)){
                closeCamera();hint.setText("Камера не поддерживает нужный формат. Используй QR с изображения или код.");return;
            }
            p.setPreviewSize(target.width,target.height);p.setPreviewFormat(ImageFormat.NV21);
            List<String> focus=p.getSupportedFocusModes();
            if(focus!=null&&focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(p);camera.setDisplayOrientation(info.orientation);
            camera.setPreviewDisplay(preview.getHolder());
            Camera.Size actual=camera.getParameters().getPreviewSize();
            int w=actual.width,h=actual.height,n=w*h*ImageFormat.getBitsPerPixel(ImageFormat.NV21)/8;
            camera.addCallbackBuffer(new byte[n]);camera.addCallbackBuffer(new byte[n]);
            camera.setPreviewCallbackWithBuffer((data,source)->sample(data,source,w,h));
            camera.startPreview();
        }catch(IOException|RuntimeException ex){
            closeCamera();hint.setText("Камера занята или недоступна. Можно вернуться и открыть QR с изображения.");
        }
    }
    private void sample(byte[] data,Camera source,int w,int h){
        if(data==null)return;
        boolean handOff=false;
        try{
            long now=SystemClock.elapsedRealtime();
            if(!resumed||now-last<170||data.length<w*h||!decodeInProgress.compareAndSet(false,true))return;
            handOff=true;last=now;
            final int gen=generation;
            final byte[] luma=Arrays.copyOf(data,w*h);
            scanner.execute(()->{
                try{
                    String hit=QrCodec.fromLuma(luma,w,h);
                    if(hit!=null)runOnUiThread(()->accept(gen,hit));
                }finally{decodeInProgress.set(false);}
            });
        }catch(RejectedExecutionException ex){if(handOff)decodeInProgress.set(false);}
        finally{if(camera==source)source.addCallbackBuffer(data);}
    }
    private void accept(int gen,String hit){
        if(!resumed||gen!=generation||isFinishing())return;
        try{
            PairCode.parse(hit);
            setResult(RESULT_OK,new Intent().putExtra("ruve-pair-qr",hit));
            finish();
        }catch(IOException ex){hint.setText(ex.getMessage());}
    }
    private void closeCamera(){
        Camera c=camera;camera=null;
        if(c==null)return;
        try{c.setPreviewCallbackWithBuffer(null);c.stopPreview();}catch(RuntimeException ignored){}
        finally{c.release();}
    }
}
