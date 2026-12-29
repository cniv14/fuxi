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
    public static boolean trusted(byte[] html){
        try{
            StringBuilder s=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(html))
                s.append(Integer.toHexString(256+(b&255)).substring(1));
            return SHA.equals(s.toString());
        }catch(Exception e){return false;}
    }
    public interface Faces {void show(boolean ready,List<View> keys);}
    private final ViewGroup grid;
    private final Faces faces;
    private final String source;
    private WebView web;
    private boolean loaded;
    private int generation;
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
            int seq=++generation;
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
            removeCallbacks(timeout);postDelayed(timeout,3000);
            String size=grid==null?"8,3":grid.getWidth()+","+grid.getHeight();
            web.evaluateJavascript("PolarUI.layout("+size+","+boxes+")",result->{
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
        android.app.AlertDialog d=new android.app.AlertDialog.Builder(c).setTitle("H5 外观接管 · 离线预览")
            .setMessage("示例布局。保留原生键字、候选和操作。关闭开关可恢复。")
            .setNegativeButton("取消",null).setPositiveButton("确认接管",(dialog,i)->enable.run()).create();
        FrameLayout stage=new FrameLayout(c);
        stage.addView(new PolarPanel(c,m,null,(ready,keys)->{
            if(d.isShowing())d.getButton(-1).setEnabled(ready);
        }),-1,(int)(155*c.getResources().getDisplayMetrics().density));
        d.setView(stage);d.show();d.getButton(-1).setEnabled(false);
    }
}
