package cn.fuxi.mpkg;
import android.app.Activity;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import android.net.Uri;
import android.content.Intent;
import android.os.*;
import androidx.core.content.FileProvider;
import java.io.*;
import java.util.UUID;
public final class ImportActivity extends Activity implements TextureView.SurfaceTextureListener {
 private Engine engine;
 private File pack;
 private String id;
 private TextureView preview;
 private TextView info;
 private boolean keep,ready,manualPause;
 private FrameLayout viewport;
 private float zoom=1f,cx=.5f,cy=.5f,lastX,lastY,ratio;
 private void adjust(){
    float width=viewport.getWidth(),height=viewport.getHeight();
    if(width<1||height<1)return;
    float sx=zoom*Math.max(1f,1.25f*height/width),sy=zoom*Math.max(1f,width/(1.25f*height));
    cx=Math.max(.5f/sx,Math.min(1f-.5f/sx,cx));
    cy=Math.max(.5f/sy,Math.min(1f-.5f/sy,cy));
    preview.setScaleX(sx);preview.setScaleY(sy);
    preview.setTranslationX((.5f-cx)*width*sx);preview.setTranslationY((.5f-cy)*height*sy);
 }
 private void controls(){
    ScaleGestureDetector pinch=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
        public boolean onScale(ScaleGestureDetector det){
            float old=zoom;
            zoom=Math.max(1f,Math.min(5f,zoom*det.getScaleFactor()));
            cx+=(det.getFocusX()/viewport.getWidth()-.5f)*(1-old/zoom)/preview.getScaleX();
            cy+=(det.getFocusY()/viewport.getHeight()-.5f)*(1-old/zoom)/preview.getScaleY();
            adjust();return true;
        }
    });
    GestureDetector taps=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
        public boolean onDown(MotionEvent e){return true;}
        public boolean onDoubleTap(MotionEvent e){zoom=1;cx=cy=.5f;adjust();return true;}
    });
    viewport.setOnTouchListener((v,e)->{
        pinch.onTouchEvent(e);taps.onTouchEvent(e);
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE && e.getPointerCount()==1){
            cx-=(e.getX()-lastX)/(v.getWidth()*preview.getScaleX());
            cy-=(e.getY()-lastY)/(v.getHeight()*preview.getScaleY());
            adjust();
        }
        int index=e.getActionMasked()==MotionEvent.ACTION_POINTER_UP&&e.getActionIndex()==0?1:0;
        lastX=e.getX(index);lastY=e.getY(index);return true;
    });
 }
 public void onCreate(Bundle state){
    super.onCreate(state);
    if(state!=null){finish();return;}
    LinearLayout root=new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);root.setGravity(Gravity.CENTER);root.setBackgroundColor(0xff101d23);
    int pad=(int)(16*getResources().getDisplayMetrics().density);
    root.setPadding(pad,pad,pad,pad);
    info=new TextView(this);info.setTextSize(16);info.setTextColor(0xffd1f4ee);info.setGravity(Gravity.CENTER);
    info.setText("正在导入场景…");root.addView(info,-1,-2);
    ratio=Math.max(.75f,Math.min(4f,getIntent().getFloatExtra("aspect",1.6f)));
    FrameLayout stage=new FrameLayout(this);
    root.addView(stage,new LinearLayout.LayoutParams(-1,0,1));
    viewport=new FrameLayout(this);viewport.setClipChildren(true);
    stage.addView(viewport,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
    stage.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,orr,ob)->{
        int vw=Math.min(r-l,Math.round((b-t)*ratio)),vh=Math.round(vw/ratio);
        if(vw>0 && (viewport.getLayoutParams().width!=vw||viewport.getLayoutParams().height!=vh))
            viewport.setLayoutParams(new FrameLayout.LayoutParams(vw,vh,Gravity.CENTER));
    });
    preview=new TextureView(this);viewport.addView(preview,-1,-1);controls();
    LinearLayout actions=new LinearLayout(this);
    for(String label:new String[]{"暂停","截取当前","实时背景"}){
        Button btn=new Button(this);btn.setText(label);
        btn.setOnClickListener(v->{
            if(!ready||engine==null)return;
            if(label.equals("暂停")){manualPause=!manualPause;engine.paused=manualPause;btn.setText(engine.paused?"继续":"暂停");}
            else save(label.equals("实时背景"));
        });
        actions.addView(btn,new LinearLayout.LayoutParams(0,-2,1));
    }
    root.addView(actions,-1,-2);setContentView(root);
    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),1);
 }
 protected void onActivityResult(int r,int status,Intent data){
    super.onActivityResult(r,status,data);
    if(status!=RESULT_OK||data==null||data.getData()==null){finish();return;}
    Uri uri=data.getData();
    if(!"content".equals(uri.getScheme())){finish();return;}
    new android.app.AlertDialog.Builder(this).setTitle("使用原生引擎打开场景")
        .setMessage("壁纸可能包含脚本。请只打开来源可信的 MPKG 文件。")
        .setNegativeButton("取消",(d,i)->finish()).setOnCancelListener(d->finish())
        .setPositiveButton("打开",(d,i)->load(uri)).show();
 }
 private void load(Uri uri){
    id=UUID.randomUUID().toString();
    File dir=new File(getFilesDir(),"live");dir.mkdirs();
    File dst=new File(dir,id+".mpkg");
    new Thread(()->{
        try(InputStream input=getContentResolver().openInputStream(uri);FileOutputStream out=new FileOutputStream(dst)){
            byte[] buf=new byte[65536];int n,total=0;
            while((n=input.read(buf))!=-1){
                if((total+=n)>134217728)throw new IOException("文件超过 128 MiB");
                out.write(buf,0,n);
            }
            try(DataInputStream in=new DataInputStream(new FileInputStream(dst))){
                if(in.readInt()!=0x08000000||in.readInt()!=0x504b474d)throw new IOException("请选择有效的 MPKG 场景文件");
            }
        }catch(Exception e){dst.delete();runOnUiThread(()->info.setText("导入失败 · "+e.getMessage()));return;}
        runOnUiThread(()->{
            if(isDestroyed()||isFinishing()){dst.delete();return;}
            pack=dst;preview.setSurfaceTextureListener(this);
            if(preview.isAvailable())onSurfaceTextureAvailable(preview.getSurfaceTexture(),preview.getWidth(),preview.getHeight());
        });
    }).start();
 }
 private void save(boolean live){
    Bitmap frame=preview.getBitmap(960,768);
    if(frame==null)return;
    int width=Math.max(1,Math.round(960/preview.getScaleX()));
    int height=Math.max(1,Math.round(768/preview.getScaleY()));
    Bitmap image=Bitmap.createBitmap(frame,Math.max(0,Math.min(960-width,Math.round(cx*960-width*.5f))),
        Math.max(0,Math.min(768-height,Math.round(cy*768-height*.5f))),width,height);
    if(image!=frame)frame.recycle();
    ready=false;
    try{
        File dir=new File(getCacheDir(),"exports");dir.mkdirs();
        File dst=File.createTempFile("scene-", ".jpg",dir);
        try(FileOutputStream out=new FileOutputStream(dst)){
            if(!image.compress(Bitmap.CompressFormat.JPEG,96,out))throw new IOException();
        }
        Uri uri=FileProvider.getUriForFile(this,getPackageName()+".files",dst);
        Intent result=new Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(live){
            try(DataOutputStream meta=new DataOutputStream(new FileOutputStream(new File(pack.getParentFile(),id+".view")))){
                meta.writeFloat(cx);meta.writeFloat(cy);meta.writeFloat(zoom);
            }
            result.putExtra("liveId",id);
        }
        setResult(RESULT_OK,result);keep=live;finish();
    }catch(Exception e){ready=true;info.setText("保存失败，请重试");}finally{image.recycle();}
 }
 public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h){
    if(engine!=null||pack==null)return;
    t.setDefaultBufferSize(960,768);onSurfaceTextureSizeChanged(t,w,h);
    info.setText("正在加载原生场景…");
    engine=new Engine(this,pack,new Surface(t),()->runOnUiThread(()->{ready=true;info.setText("双指缩放   ·   拖动取景   ·   双击复位");}),
        ()->runOnUiThread(()->{ready=false;info.setText("无法渲染，请检查场景及 OpenGL ES 3 支持");}));
 }
 public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){
    adjust();
 }
 public void onSurfaceTextureUpdated(SurfaceTexture t){}
 public boolean onSurfaceTextureDestroyed(SurfaceTexture t){stop();return true;}
 private void stop(){ready=false;if(engine!=null)engine.close();engine=null;}
 protected void onPause(){if(engine!=null)engine.paused=true;super.onPause();}
 protected void onResume(){super.onResume();if(engine!=null)engine.paused=manualPause;}
 protected void onDestroy(){stop();if(!keep&&pack!=null)pack.delete();super.onDestroy();}
}
