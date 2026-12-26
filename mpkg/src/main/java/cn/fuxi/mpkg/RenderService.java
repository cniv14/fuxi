package cn.fuxi.mpkg;
import android.app.*;
import android.content.*;
import android.hardware.display.*;
import android.os.*;
import android.view.*;
import android.webkit.*;
import java.io.*;
import java.util.*;

public final class RenderService extends Service {
    private final Map<String,Renderer> sessions=new HashMap<>();
    private final Messenger channel=new Messenger(new Handler(Looper.getMainLooper(),msg->{
        Bundle b=msg.getData();
        String token=b.getString("token","");
        Renderer old=sessions.remove(token);
        if(old!=null)old.close();
        if(msg.what==1){
            String id=b.getString("id","");
            Surface surface=b.getParcelable("surface");
            if(surface==null)return true;
            try{
                if(!id.matches("[0-9a-f-]{36}"))return true;
                File src=new File(new File(getFilesDir(),"live"),id);
                if(!src.isFile()||src.length()>24000000)return true;
                Renderer renderer=new Renderer();
                sessions.put(token,renderer);
                try{renderer.open(surface,src);}
                catch(Exception e){renderer.close();sessions.remove(token);}
            }finally{surface.release();}
        }
        return true;
    }));
    @Override public IBinder onBind(Intent intent){return channel.getBinder();}
    @Override public void onDestroy(){
        for(Renderer r:sessions.values())r.close();
        sessions.clear();
        super.onDestroy();
    }
    private static String read(InputStream in)throws IOException{
        try(InputStream source=in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[65536];int n;
            while((n=source.read(buf))!=-1)out.write(buf,0,n);
            return out.toString("UTF-8");
        }
    }
    private final class Renderer {
        VirtualDisplay display;
        Presentation panel;
        WebView web;
        void open(Surface surface,File src){
            display=getSystemService(DisplayManager.class).createVirtualDisplay("Fuxi wallpaper",960,768,160,surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY|DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
            panel=new Presentation(RenderService.this,display.getDisplay());
            web=new WebView(panel.getContext());
            WebSettings s=web.getSettings();
            s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setBlockNetworkLoads(true);s.setJavaScriptEnabled(true);
            panel.setContentView(web);
            panel.show();
            new Thread(()->{
                try{
                    String html=read(getAssets().open("player.html")),script=read(new FileInputStream(src));
                    new Handler(Looper.getMainLooper()).post(()->{
                        if(web==null)return;
                        web.setWebViewClient(new WebViewClient(){
                            @Override public boolean shouldOverrideUrlLoading(WebView w,String url){return true;}
                            @Override public void onPageFinished(WebView w,String u){w.evaluateJavascript(script,null);}
                        });
                        web.loadDataWithBaseURL("https://preview.invalid/",html,"text/html","UTF-8",null);
                    });
                }catch(IOException ignored){}
            }).start();
        }
        void close(){
            if(panel!=null)panel.dismiss();
            if(web!=null){web.destroy();web=null;}
            if(display!=null)display.release();
        }
    }
}
