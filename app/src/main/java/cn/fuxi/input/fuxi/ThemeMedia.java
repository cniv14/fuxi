package cn.fuxi.input.fuxi;

import android.content.*;
import android.graphics.*;
import android.media.*;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.nio.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Portable visual protocol v1. No HTML-to-app channel, network or keyboard events. */
public final class ThemeMedia {
    public static final String[] SLOTS={"base","surface","overlay","stamp","tap"};
    public static final String[] LABELS={"基层网页","键面网页","上层网页","键角图案","本地短音"};
    private static final String[] REVIEW={
        "e7764e59ef6df38dc1b2c6da15957bea2fa01ae25e910c004e1af4546113dc60",
        "7d616c33877520cd117969f33479c866e52bc876b7f26b915401e737a671b5ab",
        "9404491e848aafd1cf02c45e564c4711bd8f501b617a38890a709a20124a765a"
    };
    private static final String[][] GALLERY={
        {"12f55ca52aea450510bee691022ceec47a875534a852bbad8504ceed2643e476","126fcc32961b68f32f9c6039a643b67793fa083a121672fb3074950bda1d4c4a","9d048ffe8337508a449985f722c971f8dc5fd65e769756ca5d94d31e6c1bda32"},
        {"8337219401135bb3aee8457ac2e325632b21f2d735e9c20ce17a1db73a966e3f","3de414e0d350856d84427ef0e827ff00f1e3d5df60153b235eb2ae96c13d5097","9efda7d591a64ca829ac0ec77f2852e6bc091f099e011dce7e4761c36e11c3bd"},
        {"bd42f3642e5a9e25fcd89ad716688646e46adcc4740ee6c3ea9f75f425201fd4","e3b1ccf0dbbdfb3bd3535f950c252488b4fd4d52f311ae12733bcfaeea199a6b","1162db7d1486c6985840ca553e5a3815aebb9cf0c4a9373f09ebaac1a8bb73ec"},
    };
    public final Map<String,byte[]> files=new LinkedHashMap<>();
    public final JSONObject spec;
    public final int available,approved;
    public final Bitmap stamp;
    public final int opacity,volume;
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("通用媒体版本、文件或参数无效");
    }
    private static int percent(JSONObject o,String key,int fallback)throws Exception{
        if(!o.has(key))return fallback;
        Object n=o.get(key);
        require(n instanceof Integer&&(Integer)n>=0&&(Integer)n<=100);
        return (Integer)n;
    }
    public ThemeMedia(JSONObject o,Map<String,byte[]> assets)throws Exception{
        require(Integer.valueOf(1).equals(o.get("version")));
        spec=o;opacity=percent(o,"opacity",65);volume=percent(o,"volume",30);
        int have=0,ok=0;Bitmap icon=null;
        for(Iterator<String> it=o.keys();it.hasNext();){
            String k=it.next();
            if(Arrays.asList("version","opacity","volume").contains(k))continue;
            int i=Arrays.asList(SLOTS).indexOf(k);
            require(i>=0&&o.get(k) instanceof String);
            String path=o.getString(k);
            String ext=i<3?"html":i==3?"png":"wav";
            require(path.matches("[a-z0-9][a-z0-9_-]{0,47}\\."+ext)&&!files.containsKey(path));
            byte[] b=assets.get(path);
            require(b!=null&&b.length>0&&b.length<=32768);
            files.put(path,b);have|=1<<i;
            if(i<3){
                byte[] hash=MessageDigest.getInstance("SHA-256").digest(b);
                StringBuilder hex=new StringBuilder();
                for(byte x:hash)hex.append(Integer.toHexString(256+(x&255)).substring(1));
                boolean reviewed=REVIEW[i].equals(hex.toString());
                for(String[] theme:GALLERY)reviewed|=theme[i].equals(hex.toString());
                if(i==0&&panel())reviewed=PolarPanel.trusted(b);
                if(!reviewed)continue;
            }else if(i==3){
                BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(b,0,b.length,bounds);
                require("image/png".equals(bounds.outMimeType)&&bounds.outWidth>0&&bounds.outWidth<=128&&bounds.outHeight>0&&bounds.outHeight<=128);
                icon=BitmapFactory.decodeByteArray(b,0,b.length);require(icon!=null);
            }else{
                require(b.length>=46&&b.length%2==0);
                ByteBuffer w=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
                int rate=w.getInt(24),size=b.length-44;
                require(w.getInt(0)==0x46464952&&w.getInt(4)==b.length-8&&w.getInt(8)==0x45564157
                    &&w.getInt(12)==0x20746d66&&w.getInt(16)==16&&w.getShort(20)==1&&w.getShort(22)==1
                    &&rate>=8000&&rate<=48000&&w.getInt(28)==rate*2&&w.getShort(32)==2&&w.getShort(34)==16
                    &&w.getInt(36)==0x61746164&&w.getInt(40)==size&&size<=rate);
            }
            ok|=1<<i;
        }
        require(have!=0&&files.size()==assets.size());
        available=have;approved=ok;stamp=icon;
    }
    public boolean panel(){return "panel1.html".equals(spec.optString("base"))||"panel2.html".equals(spec.optString("base"));}
    public byte[] bytes(int i){return files.get(spec.optString(SLOTS[i]));}
    private final Paint iconPaint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds=new RectF();
    public void mark(Canvas c,float right,float top,float size,int alpha){
        if(stamp==null||size<=0)return;
        iconPaint.setAlpha(alpha*255/100);
        bounds.set(right-size,top,right,top+size);
        c.drawBitmap(stamp,null,bounds,iconPaint);
    }

    /** Only reviewed CSS-only documents. Mounted solely as touch-transparent visual children. */
    public View layer(Context c,int i,int mask,int alpha){
        if((i==0&&panel())||i<0||i>=3||(mask&approved&(1<<i))==0||alpha==0||Build.VERSION.SDK_INT<26)return null;
        return new Sheet(c,new String(bytes(i),java.nio.charset.StandardCharsets.UTF_8),alpha);
    }
    @android.annotation.TargetApi(26)
    private static final class Sheet extends FrameLayout {
        private final String html;
        private WebView page;
        Sheet(Context c,String content,int alpha){
            super(c);html=content;setAlpha(alpha/100f);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent e){return false;}
        @Override public boolean dispatchGenericMotionEvent(MotionEvent e){return false;}
        @Override protected void onAttachedToWindow(){
            super.onAttachedToWindow();
            try{
                WebView w=new WebView(getContext());page=w;
                w.setBackgroundColor(0);w.setFocusable(false);w.setLongClickable(false);
                WebSettings s=w.getSettings();
                s.setJavaScriptEnabled(false);s.setBlockNetworkLoads(true);s.setBlockNetworkImage(true);
                s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setDomStorageEnabled(false);
                s.setGeolocationEnabled(false);s.setSupportMultipleWindows(false);
                w.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
                    @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                        return new WebResourceResponse("text/plain","utf-8",new ByteArrayInputStream(new byte[0]));
                    }
                    @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){
                        if(v==page)clearPage();return true;
                    }
                });
                addView(w,-1,-1);
                String safe="<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'\">"+html;
                w.loadData(android.util.Base64.encodeToString(safe.getBytes(java.nio.charset.StandardCharsets.UTF_8),android.util.Base64.NO_WRAP),"text/html","base64");
            }catch(RuntimeException|LinkageError e){clearPage();}
        }
        private void clearPage(){
            WebView old=page;page=null;
            if(old!=null){removeView(old);old.destroy();}
        }
        @Override public void onVisibilityAggregated(boolean visible){
            super.onVisibilityAggregated(visible);
            if(page!=null){if(visible)page.onResume();else page.onPause();}
        }
        @Override protected void onDetachedFromWindow(){clearPage();super.onDetachedFromWindow();}
    }
    public static final class Tap {
        private static final ExecutorService IO=Executors.newSingleThreadExecutor();
        private SoundPool pool;
        private AudioManager audio;
        private int sample;
        private long last;
        private volatile int epoch;
        public void close(){
            epoch++;
            if(pool!=null){pool.release();pool=null;}
        }
        public void open(Context c,ThemeMedia media,int mask,int volume){
            close();
            if(media==null||(mask&media.approved&16)==0||volume<=0)return;
            final int ticket=epoch;
            final byte[] data=media.bytes(4);
            final Context app=c.getApplicationContext();
            audio=(AudioManager)app.getSystemService(Context.AUDIO_SERVICE);
            IO.execute(()->{
                if(ticket!=epoch)return;
                SoundPool bank=null;
                try{
                    AudioAttributes attr=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
                    bank=new SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attr).build();
                    File f=File.createTempFile("tap-",".wav",app.getCacheDir());
                    int sound;
                    try{
                        try(FileOutputStream out=new FileOutputStream(f)){out.write(data);}
                        try(FileInputStream in=new FileInputStream(f)){sound=bank.load(in.getFD(),0,data.length,1);}
                    }finally{f.delete();}
                    SoundPool ready=bank;
                    new Handler(Looper.getMainLooper()).post(()->{
                        if(ticket!=epoch||sound==0)ready.release();
                        else{pool=ready;sample=sound;}
                    });
                }catch(Exception ignored){if(bank!=null)bank.release();}
            });
        }
        public void play(int volume){
            if(volume<=0)return;
            float gain=Math.min(100,volume)/100f;
            long now=SystemClock.uptimeMillis();
            if(pool==null||now-last<55)return;
            try{
                if(audio.getRingerMode()==AudioManager.RINGER_MODE_NORMAL&&audio.getStreamVolume(AudioManager.STREAM_SYSTEM)>0
                    &&pool.play(sample,gain,gain,1,0,1f)!=0)last=now;
            }catch(RuntimeException ignored){}
        }
    }
}
