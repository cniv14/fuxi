package io.wallpaperengine.wrapper;
import android.content.Context;
import android.graphics.PointF;
public final class SceneLib {
 static { System.loadLibrary("scenejni"); }
 public native void init(String path,String build,android.content.res.AssetManager assets);
 public native void setLanguage(String language);
 public native int initContext(Context context);
 public native void destroyContext(int id);
 public native void initScene(int id,String path,int shadows);
 public native void shutdownScene(int id);
 public native void resizeScene(int id,int width,int height);
 public native void updateScene(int id);
 public native boolean getSceneCanvasSize(int id,PointF out);
 public native String getWallpaperType(String path);
 public native boolean isWallpaperVersionValid(String path);
 public native void sendGravityInput(int id,float x,float y,float z);
 public native void sendNormalizedParallaxOffset(int id,boolean active,float x,float y,float a,float b);
 public native void sendTouchInput(int id,boolean down,float x,float y);
 public native void sendFreeAlignmentXForm(int id,float[] transform);
}
