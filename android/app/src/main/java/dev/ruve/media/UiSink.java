package dev.ruve.media;
import android.graphics.Bitmap;
import java.util.Map;
public interface UiSink { void update(String json,Bitmap cover,Bitmap wallpaper,Map<String,Bitmap> thumbnails); }

