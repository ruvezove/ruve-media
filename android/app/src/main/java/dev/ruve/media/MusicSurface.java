package dev.ruve.media;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.View;

/** The widget's fixed gradient and 450 ms cover accent, with no audio capture. */
final class MusicSurface extends View {
    private static final int FALLBACK=0xff363636;
    private final Paint paint=new Paint();
    private final ArgbEvaluator evaluator=new ArgbEvaluator();
    private int tint=FALLBACK,target=FALLBACK;
    private ValueAnimator animation,wallFade;
    private Bitmap wall,previousWall;
    private final Paint wallpaperPaint=new Paint(Paint.FILTER_BITMAP_FLAG|Paint.DITHER_FLAG);
    private final Paint atmosphere=new Paint(Paint.ANTI_ALIAS_FLAG),shade=new Paint();
    private final RectF destination=new RectF();
    private float wallpaperMix=1f,accentMotion=1f;

    void setWallpaper(Bitmap next,boolean animated){
        if(next==wall&&previousWall==null)return;
        if(wallFade!=null){wallFade.cancel();wallFade=null;}
        previousWall=wall;wall=next;
        if(!animated||!isAttachedToWindow()||!ValueAnimator.areAnimatorsEnabled()){
            wallpaperMix=1f;previousWall=null;invalidate();return;
        }
        wallpaperMix=0f;
        wallFade=ValueAnimator.ofFloat(0f,1f);
        wallFade.setDuration(430);
        wallFade.addUpdateListener(a->{
            wallpaperMix=(float)a.getAnimatedValue();
            if(wallpaperMix>=1f)previousWall=null;
            invalidate();
        });
        wallFade.start();
    }

    MusicSurface(Context context){super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}

    void setArtwork(Bitmap image){
        int next=image==null?FALLBACK:dominant(image);
        if(next==target)return;
        target=next;
        if(animation!=null)animation.cancel();
        if(!isAttachedToWindow()||!ValueAnimator.areAnimatorsEnabled()){tint=next;accentMotion=1f;recolor();return;}
        animation=ValueAnimator.ofObject(evaluator,tint,next);
        animation.setDuration(450);
        animation.addUpdateListener(a->{tint=(int)a.getAnimatedValue();accentMotion=a.getAnimatedFraction();recolor();});
        animation.start();
    }
    @Override protected void onDetachedFromWindow(){
        if(animation!=null)animation.cancel();
        if(wallFade!=null)wallFade.cancel();
        wall=null;previousWall=null;wallpaperMix=1f;tint=target;accentMotion=1f;recolor();super.onDetachedFromWindow();
    }
    int accentColor(){return target;}
    Bitmap wallpaper(){return wall;}
    private void recolor(){
        float h=getHeight();
        if(h>0)paint.setShader(new LinearGradient(0,0,0,h,new int[]{
            Color.rgb(Color.red(tint)*35/100,Color.green(tint)*35/100,Color.blue(tint)*35/100),
            Color.rgb(Color.red(tint)*19/100,Color.green(tint)*19/100,Color.blue(tint)*19/100),
            Color.rgb(Color.red(tint)*4/100,Color.green(tint)*4/100,Color.blue(tint)*4/100),
            Color.BLACK
        },new float[]{0,.4f,.63f,.84f},Shader.TileMode.CLAMP));
        if(getWidth()>0&&h>0){
            float x=getWidth()*(.27f+accentMotion*.34f);
            int glow=(tint&0xffffff)|((12+(int)(10*Math.sin(accentMotion*Math.PI)))<<24);
            atmosphere.setShader(new RadialGradient(x,h*.27f,Math.max(getWidth(),h)*.68f,
                glow,tint&0xffffff,Shader.TileMode.CLAMP));
        }
        invalidate();
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh){recolor();}
    private void drawWallpaper(Canvas c,Bitmap image,int opacity){
        if(image==null||opacity==0)return;
        float scale=Math.max(getWidth()/(float)image.getWidth(),getHeight()/(float)image.getHeight());
        float dx=(getWidth()-image.getWidth()*scale)*.5f;
        float dy=(getHeight()-image.getHeight()*scale)*.5f;
        destination.set(dx,dy,dx+image.getWidth()*scale,dy+image.getHeight()*scale);
        wallpaperPaint.setAlpha(opacity);c.drawBitmap(image,null,destination,wallpaperPaint);
    }
    @Override protected void onDraw(Canvas c){
        c.drawRect(0,0,getWidth(),getHeight(),paint);
        if(wall!=null||previousWall!=null){
            drawWallpaper(c,previousWall,255);
            drawWallpaper(c,wall,Math.round(wallpaperMix*255));
            shade.setColor(0xaf000000);c.drawRect(0,0,getWidth(),getHeight(),shade);
        }
        c.drawRect(0,0,getWidth(),getHeight(),atmosphere);
    }

    static int dominant(Bitmap image){
        final int size=32;int[] pixels=new int[size*size];
        Bitmap scaled=Bitmap.createScaledBitmap(image,size,size,true);
        scaled.getPixels(pixels,0,size,0,0,size,size);
        if(scaled!=image)scaled.recycle();
        double[][] bins=new double[18][6];
        float[] hsv=new float[3];int area=0;
        for(int y=4;y<28;y++)for(int x=4;x<28;x++){
            int p=pixels[y*size+x]; if(Color.alpha(p)<160)continue;
            area++;
            Color.colorToHSV(p,hsv);
            float v=hsv[2],s=hsv[1];if(v<.19f||v*s<.105f||s<.24f)continue;
            double angle=hsv[0]*Math.PI/180, weight=s*Math.sqrt(v);
            double[] bin=bins[Math.round(hsv[0]/20)%18];
            bin[0]+=weight;bin[1]++;bin[2]+=Math.cos(angle)*weight;bin[3]+=Math.sin(angle)*weight;bin[4]+=s*weight;bin[5]+=v*weight;
        }
        double best=0;int index=0;
        for(int i=0;i<18;i++){
            double w=blend(bins,i,0);
            if(w>best){best=w;index=i;}
        }
        if(area<24||best<=0||bins[index][1]+bins[(index+17)%18][1]+bins[(index+1)%18][1]<Math.max(12,area*.09))return FALLBACK;
        float hue=(float)((Math.atan2(blend(bins,index,3),blend(bins,index,2))*180/Math.PI+360)%360);
        return Color.HSVToColor(new float[]{hue,(float)Math.min(.85,Math.max(.40,blend(bins,index,4)/best)),(float)Math.min(.94,Math.max(.62,blend(bins,index,5)/best))});
    }
    private static double blend(double[][] bins,int i,int j){return bins[i][j]+.55*(bins[(i+17)%18][j]+bins[(i+1)%18][j]);}
}

