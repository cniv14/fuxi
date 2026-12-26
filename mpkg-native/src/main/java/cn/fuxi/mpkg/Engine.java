package cn.fuxi.mpkg;
import android.content.Context;
import android.graphics.PointF;
import android.opengl.*;
import android.os.*;
import android.util.Log;
import android.view.Surface;
import java.io.File;
import io.wallpaperengine.wrapper.SceneLib;
import static android.opengl.EGL14.*;

final class Engine {
 static final HandlerThread thread=new HandlerThread("SceneGL");
 static {thread.start();}
 static final Handler gl=new Handler(thread.getLooper());
 static SceneLib lib;
 private EGLDisplay display=EGL_NO_DISPLAY;
 private EGLSurface win=EGL_NO_SURFACE;
 private EGLContext ctx=EGL_NO_CONTEXT;
 private int id;
 private Surface surface;
 private volatile boolean closed;
 volatile boolean paused;
 private int frames;
 private final Context app;
 private final File file;
 private final Runnable ready,fail;
 Engine(Context c,File f,Surface s,Runnable ok,Runnable error){
    app=c.getApplicationContext();file=f;surface=s;ready=ok;fail=error;
    gl.post(this::open);
 }
 void close(){closed=true;gl.post(this::release);}
 void check(boolean v){if(!v)throw new IllegalStateException("EGL "+Integer.toHexString(eglGetError()));}
 void open(){
    if(closed)return;
    try {
        display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        int[] count=new int[2];
        check(eglInitialize(display,count,0,count,1));
        EGLConfig[] configs=new EGLConfig[1];
        int[] attrs={EGL_RENDERABLE_TYPE,EGL_OPENGL_ES2_BIT,EGL_SURFACE_TYPE,EGL_WINDOW_BIT,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_DEPTH_SIZE,16,EGL_NONE};
        check(eglChooseConfig(display,attrs,0,configs,0,1,count,0)&&count[0]>0);
        ctx=eglCreateContext(display,configs[0],EGL_NO_CONTEXT,new int[]{EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},0);
        win=eglCreateWindowSurface(display,configs[0],surface,new int[]{EGL_NONE},0);
        current();
        if(lib==null){
            io.wallpaperengine.weutil.SupportFileLoader.assets=app.getAssets();
            SceneLib l=new SceneLib();
            l.init(app.getFilesDir().getAbsolutePath(),"1797623743",app.getAssets());
            l.setLanguage(java.util.Locale.getDefault().toLanguageTag());lib=l;
        }
        String path=file.getAbsolutePath();
        Log.i("FXScene","GL "+GLES30.glGetString(GLES30.GL_VERSION)+" type="+lib.getWallpaperType(path));
        id=lib.initContext(app);
        check(id!=0);
        lib.shutdownScene(id);
        lib.initScene(id,path,1);
        lib.resizeScene(id,960,768);
        PointF canvas=new PointF();
        Log.i("FXScene","scene="+lib.getSceneCanvasSize(id,canvas)+" "+canvas);
        draw();
    }catch(Throwable e){failed(e);}
 }
 void current(){check(eglMakeCurrent(display,win,win,ctx));}
 void failed(Throwable e){Log.e("FXScene","render failed",e);closed=true;release();fail.run();}
 final Runnable loop=this::draw;
 void draw(){
    if(closed)return;
    try{
        if(!paused || frames<3){
            current();
            lib.updateScene(id);
            check(eglSwapBuffers(display,win));
            if(++frames==3)ready.run();
        }
        gl.postDelayed(loop,paused?100:33);
    }catch(Throwable e){failed(e);}
 }
 void release(){
    gl.removeCallbacks(loop);
    if(display!=EGL_NO_DISPLAY){
        if(id!=0){
            eglMakeCurrent(display,win,win,ctx);
            lib.shutdownScene(id);lib.destroyContext(id);id=0;
        }
        eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
        if(win!=EGL_NO_SURFACE)eglDestroySurface(display,win);
        if(ctx!=EGL_NO_CONTEXT)eglDestroyContext(display,ctx);
        eglTerminate(display);display=EGL_NO_DISPLAY;
    }
    if(surface!=null){surface.release();surface=null;}
 }
}
