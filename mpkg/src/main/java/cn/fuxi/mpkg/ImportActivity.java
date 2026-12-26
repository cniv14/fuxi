package cn.fuxi.mpkg;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.*;
import androidx.core.content.FileProvider;
import java.io.*;
import android.view.*;
import android.webkit.*;
import android.util.Base64;
import org.json.*;

public final class ImportActivity extends Activity {
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(!"cn.fuxi".equals(getCallingPackage())){finish();return;}
        TextView status=new TextView(this);
        status.setText("正在读取 MPKG 壁纸…");
        status.setPadding(60,50,60,50);
        setContentView(status);
        if(state==null)startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),1);
        else if(state.getBoolean("busy"))finish();
    }
    private boolean busy;
    private WebView web;
    private boolean saving;
    private byte[] read(InputStream input)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] b=new byte[16384];int n;
        while((n=input.read(b))!=-1)out.write(b,0,n);
        return out.toByteArray();
    }
    private void preview(File sky,String html,String json){
        if(isFinishing()||isDestroyed())return;
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        web=new WebView(this);
        WebSettings settings=web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,String url){return true;}
            @Override public void onPageFinished(WebView w,String url){
                w.evaluateJavascript("loadScene("+json+")",null);
            }
        });
        panel.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout actions=new LinearLayout(this);
        for(String title:new String[]{"用全景","截取当前","实时背景"}){
            Button b=new Button(this);b.setText(title);
            actions.addView(b,new LinearLayout.LayoutParams(0,-2,1));
            b.setOnClickListener(v->{
                if(saving)return;
                if(title.equals("用全景")){deliver(sky,true);return;}
                saving=true;
                boolean live=title.equals("实时背景");
                web.evaluateJavascript("ready?JSON.stringify([c.toDataURL('image/jpeg',.95).split(',')[1],x,y,+el('zoom').value]):null",
                    r->save(sky,r,live?json:null));
            });
        }
        panel.addView(actions);
        setContentView(panel);
        web.loadDataWithBaseURL("https://preview.invalid/",html,"text/html","UTF-8",null);
    }
    private void fail(String reason){
        saving=false;Toast.makeText(this,reason,Toast.LENGTH_LONG).show();
    }
    private String activeId="";
    private void save(File sky,String r,String payload){
        if(r==null || r.length()<100 || r.length()>24000000){fail("尚未生成画面");return;}
        new Thread(()->{
            try{
                JSONArray capture=new JSONArray((String)new JSONTokener(r).nextValue());
                File file=File.createTempFile("capture",".jpg",sky.getParentFile());
                try(FileOutputStream out=new FileOutputStream(file)){
                    out.write(Base64.decode(capture.getString(0),Base64.DEFAULT));
                }
                if(payload!=null){
                    capture.remove(0);
                    activeId=java.util.UUID.randomUUID().toString();
                    File folder=new File(getFilesDir(),"live");
                    folder.mkdirs();
                    try(FileOutputStream out=new FileOutputStream(new File(folder,activeId))){
                        out.write(("live("+payload+","+capture+")").getBytes("UTF-8"));
                    }
                    File[] previous=folder.listFiles();
                    if(previous!=null)for(File old:previous)if(!old.getName().equals(activeId) && old.lastModified()<System.currentTimeMillis()-86400000L)old.delete();
                }
                runOnUiThread(()->deliver(file,false));
            }catch(Exception e){runOnUiThread(()->fail("保存失败"));}
        }).start();
    }
    private void deliver(File file,boolean panorama){
        Uri uri=FileProvider.getUriForFile(this,"cn.fuxi.mpkg.files",file);
        setResult(RESULT_OK,new Intent().putExtra("liveId",activeId).putExtra("panorama",panorama).setData(uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        finish();
    }
    @Override protected void onDestroy(){
        if(web!=null){web.destroy();web=null;}
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        out.putBoolean("busy",busy);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK || data==null || data.getData()==null){finish();return;}
        busy=true;
        new Thread(()->convert(data.getData())).start();
    }
    private void convert(Uri source){
        File temp=null,output=null;
        try{
            File dir=new File(getCacheDir(),"exports");
            dir.mkdirs();
            File[] old=dir.listFiles();
            if(old!=null)for(File file:old)if(file.lastModified()<System.currentTimeMillis()-60000)file.delete();
            temp=File.createTempFile("src",".mpkg",getCacheDir());
            try(InputStream in=getContentResolver().openInputStream(source);OutputStream out=new FileOutputStream(temp)){
                byte[] bytes=new byte[65536];
                int count,total=0;
                while((count=in.read(bytes))!=-1){
                    total+=count;
                    if(total>MobilePack.LIMIT)throw new IOException("文件超过 128 MiB");
                    out.write(bytes,0,count);
                }
            }
            output=File.createTempFile("wall",".zip",dir);
            Scene scene=new Scene();
            boolean panorama=MobilePack.convert(temp,output,scene);
            if(panorama){
                File sky=output;
                String html;
                try(InputStream in=getAssets().open("player.html")){html=new String(read(in),"UTF-8");}
                String json;
                try(InputStream in=new FileInputStream(sky)){
                    json=new JSONObject().put("sky",Base64.encodeToString(read(in),Base64.NO_WRAP))
                        .put("scripts",scene.scripts).put("models",scene.models).toString();
                }
                runOnUiThread(()->preview(sky,html,json));
                return;
            }
            Uri uri=FileProvider.getUriForFile(this,"cn.fuxi.mpkg.files",output);
            runOnUiThread(()->{
                setResult(RESULT_OK,new Intent().putExtra("liveId",activeId).putExtra("panorama",panorama).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                finish();
            });
        }catch(Exception e){
            if(output!=null)output.delete();
            runOnUiThread(()->{Toast.makeText(this,"MPKG 导入失败 · "+e.getMessage(),Toast.LENGTH_LONG).show();finish();});
        }finally{if(temp!=null)temp.delete();}
    }
}
