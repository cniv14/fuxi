package cn.fuxi.input.fuxi;

import android.content.Context;
import android.view.*;
import android.widget.*;
import android.webkit.*;
import java.io.*;
import java.security.MessageDigest;
import android.graphics.Rect;
import java.util.*;

@android.annotation.TargetApi(26)
public final class PolarPanel extends FrameLayout {
    private static final String SHA="8173c8501759547effc2feb12a27b0ec1d2bf02a2a62b3adc765e9ece1ebc3bc";
    private static final String SHELL="a7d61c6b3253cc5f55ffea29b1f9d2cf902bbc7b3bd72f0495c7e9d8b3caad5f";
    private static final String MARK="// AUTHOR\n";
    private static final String COLOR="\"#[0-9a-fA-F]{6}\"";
    private static final java.util.regex.Pattern RULE=java.util.regex.Pattern.compile(
        "PolarUI\\.(?:action\\(\"deck\","+COLOR+"|style\\(\"(?:all|north|middle|south|edge|wide|night)\","+COLOR+",(?:[0-9]|1[0-9]|2[0-4]))\\);");
    private static final String MODEL_SHELL="a8856cbd8c2aeb9cb78b35613e580edd507b8f3d649219521b655366eafa1049";
    private static final java.util.regex.Pattern MODEL=java.util.regex.Pattern.compile(
        "PolarUI\\.model\\(\"TU9DMw[A-Za-z0-9+/]++={0,2}\",\"iVBORw0KGgo[A-Za-z0-9+/]++={0,2}\"\\);");
    private static final java.util.regex.Pattern MOTION=java.util.regex.Pattern.compile(
        "PolarUI\\.motion\\(-?(?:1|0(?:\\.[0-9]{1,2})?),[1-9][0-9]{1,3}\\);");
    private static final String TOOL="(?:theme|Layouts|width|punct|language|Emoji|Edit)";
    private static final java.util.regex.Pattern BAR=java.util.regex.Pattern.compile(
        "// toolbar=("+TOOL+"(?:,"+TOOL+"){0,5})");
    // Parsed once at load, never a JS-to-host command. Always retain native safety exits.
    public static List<String> toolbar(ThemeMedia m){
        byte[] data=m.bytes(0);
        if(!m.panel()||!trusted(data))return Collections.emptyList();
        String page=new String(data,java.nio.charset.StandardCharsets.UTF_8);
        for(String line:page.split("\n")){
            java.util.regex.Matcher match=BAR.matcher(line);
            if(!match.matches())continue;
            Set<String> items=new LinkedHashSet<>();
            items.add("picker");items.addAll(Arrays.asList(match.group(1).split(",")));
            items.add("settings");items.add("hide");
            return new ArrayList<>(items);
        }
        return Collections.emptyList();
    }
    public static boolean trusted(byte[] html){
        if(html==null||html.length>32768)return false;
        if(SHA.equals(fingerprint(html)))return true;
        java.nio.charset.Charset utf=java.nio.charset.StandardCharsets.UTF_8;
        String page=new String(html,utf);
        if(!Arrays.equals(page.getBytes(utf),html))return false;
        int i=page.indexOf(MARK);
        if(i<0||!page.endsWith("\n</script>"))return false;
        int start=i+MARK.length(),end=page.length()-10;
        if(end<=start)return false;
        String digest=fingerprint(page.substring(0,start).getBytes(utf));
        boolean modelShell=MODEL_SHELL.equals(digest);
        if(!modelShell&&!SHELL.equals(digest))return false;
        String[] lines=page.substring(start,end).split("\n",-1);
        if(lines.length>24)return false;
        boolean model=false,motion=false,bar=false;
        for(String line:lines){
            if(RULE.matcher(line).matches())continue;
            if(!modelShell)return false;
            if(!bar&&BAR.matcher(line).matches()){bar=true;continue;}
            if(!model&&MODEL.matcher(line).matches()){model=true;continue;}
            if(model&&!motion&&MOTION.matcher(line).matches()){motion=true;continue;}
            return false;
        }
        return true;
    }
    public static String fingerprint(byte[] html){
        try{
            StringBuilder s=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(html))
                s.append(Integer.toHexString(256+(b&255)).substring(1));
            return s.toString();
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    public interface Faces {void show(boolean ready,List<View> keys);}
    private final ViewGroup grid;
    private final Faces faces;
    private final String source;
    private WebView web;
    private boolean loaded;
    private int generation;
    private String lastLayout;
    private List<View> lastKeys=Collections.emptyList();
    private final Runnable timeout=this::close;
    private final OnLayoutChangeListener resize=(v,a,b,c,d,e,f,g,h)->render();
    public PolarPanel(Context c,ThemeMedia media,ViewGroup grid,Faces faces){
        super(c);
        byte[] html=media.bytes(0);
        if(!media.panel()||!trusted(html))throw new IllegalArgumentException();
        source=android.util.Base64.encodeToString(html,android.util.Base64.NO_WRAP);
        this.grid=grid;this.faces=faces;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){return false;}
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e){return false;}
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(grid!=null)grid.addOnLayoutChangeListener(resize);
        try{
            WebView w=new WebView(getContext());web=w;
            w.setAlpha(0);w.setFocusable(false);w.setLongClickable(false);
            WebSettings s=w.getSettings();
            s.setBlockNetworkLoads(true);s.setAllowFileAccess(false);s.setAllowContentAccess(false);
            s.setDomStorageEnabled(false);s.setJavaScriptEnabled(true);
            w.setWebViewClient(new WebViewClient(){
                @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                    return new WebResourceResponse("text/plain","utf-8",new ByteArrayInputStream(new byte[0]));
                }
                @Override public void onPageFinished(WebView v,String url){if(v==web){loaded=true;render();}}
                @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){if(v==web)close();return true;}
            });
            addView(w,-1,-1);
            postDelayed(timeout,4000);
            w.loadData(source,"text/html","base64");
        }catch(RuntimeException|LinkageError e){close();}
    }
    private void collect(ViewGroup group,int depth,List<View> keys){
        if(depth>5)return;
        for(int i=0;i<group.getChildCount()&&keys.size()<161;i++){
            View v=group.getChildAt(i);
            if(v.getVisibility()!=VISIBLE||v.getWidth()==0||v.getHeight()==0)continue;
            if(v.getClass().getName().equals("n01")||grid.getClass().getName().equals("cn.fuxi.input.fuxi.KeyboardGrid")&&depth==0)keys.add(v);
            else if(v instanceof ViewGroup&&!v.getClass().getName().endsWith(".WallLayer"))collect((ViewGroup)v,depth+1,keys);
        }
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){render();}
    private void render(){
        if(!loaded||web==null||getWidth()==0||getHeight()==0)return;
        try{

            List<View> keys=new ArrayList<>();
            StringJoiner boxes=new StringJoiner(",","[","]");
            if(grid==null){
                for(int i=0;i<24;i++)boxes.add("["+i%8+","+i/8+",1,1]");
            }else{
                collect(grid,0,keys);
                Rect r=new Rect();
                for(View key:keys){
                    r.set(0,0,key.getWidth(),key.getHeight());
                    grid.offsetDescendantRectToMyCoords(key,r);
                    boxes.add("["+r.left+","+r.top+","+r.width()+","+r.height()+"]");
                }
            }

            String size=grid==null?"8,3":grid.getWidth()+","+grid.getHeight();
            boolean night=(getResources().getConfiguration().uiMode&48)==32;
            String request="PolarUI.layout("+size+","+boxes+","+night+")";
            // Changing a native background can trigger another layout with unchanged geometry.
            if(request.equals(lastLayout)&&lastKeys.equals(keys))return;
            lastLayout=request;lastKeys=keys;
            int seq=++generation;
            removeCallbacks(timeout);postDelayed(timeout,3000);
            web.evaluateJavascript(request,result->{
                if(seq!=generation||web==null)return;
                if(!"true".equals(result)){close();return;}
                web.postVisualStateCallback(seq,new WebView.VisualStateCallback(){
                    @Override public void onComplete(long id){
                        if(id!=generation||web==null)return;
                        removeCallbacks(timeout);web.setAlpha(1);faces.show(true,keys);
                    }
                });
            });
        }catch(RuntimeException e){close();}
    }
    private void close(){
        lastLayout=null;lastKeys=Collections.emptyList();
        generation++;loaded=false;removeCallbacks(timeout);
        WebView w=web;web=null;
        if(w!=null){faces.show(false,Collections.emptyList());removeView(w);w.destroy();}
    }
    @Override public void onVisibilityAggregated(boolean visible){
        super.onVisibilityAggregated(visible);
        if(web!=null){if(visible)web.onResume();else web.onPause();}
    }
    @Override protected void onDetachedFromWindow(){
        if(grid!=null)grid.removeOnLayoutChangeListener(resize);
        close();super.onDetachedFromWindow();
    }
    public static void confirm(Context c,ThemeMedia m,Runnable enable){
        confirm(c,m,null,enable);
    }
    public static void confirm(Context c,ThemeMedia m,ViewGroup sample,Runnable enable){
        android.app.AlertDialog d=new android.app.AlertDialog.Builder(c).setTitle("H5 外观接管 · 离线预览")
            .setMessage("虚拟键位 · 离线运行已校验的视觉脚本。保留原生键字与候选。关闭开关可恢复。\n页面 SHA-256 · "+fingerprint(m.bytes(0)).substring(0,16))
            .setNegativeButton("取消",null).setPositiveButton("确认接管",(dialog,i)->enable.run()).create();
        FrameLayout stage=new FrameLayout(c);
        int height=(int)(180*c.getResources().getDisplayMetrics().density);
        stage.addView(new PolarPanel(c,m,sample,(ready,keys)->{
            if(d.isShowing())d.getButton(-1).setEnabled(ready);
        }),-1,height);
        if(sample!=null)stage.addView(sample,-1,height);
        d.setView(stage);d.show();d.getButton(-1).setEnabled(false);
    }
}
