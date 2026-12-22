package cn.fuxi.voice;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.*;
import android.os.Bundle;
import android.widget.*;
import java.io.*;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.json.JSONObject;

public final class Listen extends Activity {
    static final String DIR="vosk-model-small-cn-0.22";
    static Model cached;
    volatile boolean cancelled,stop;
    Button done;
    ProgressBar level;
    TextView status;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if(!"cn.fuxi".equals(getCallingPackage()) ||
            getPackageManager().checkSignatures(getPackageName(),"cn.fuxi")!=PackageManager.SIGNATURE_MATCH){
            finish();return;
        }
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int gap=(int)(24*getResources().getDisplayMetrics().density);
        panel.setPadding(gap,gap,gap,gap);
        status=new TextView(this);status.setText("正在加载离线中文模型…");status.setTextSize(18);
        panel.addView(status);
        level=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        level.setProgressTintList(android.content.res.ColorStateList.valueOf(getIntent().getIntExtra("accent",0xff00786b)));
        if(getIntent().getBooleanExtra("motion",true))panel.addView(level);
        status.setMaxLines(6);
        done=new Button(this);done.setEnabled(false);done.setText("完成识别");
        done.setOnClickListener(v->{stop=true;done.setEnabled(false);});
        panel.addView(done);
        Button back=new Button(this);back.setText("取消");back.setOnClickListener(v->{cancelled=true;finish();});
        panel.addView(back);setContentView(panel);
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==0)start();
        else requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},1);
    }
    @Override public void onRequestPermissionsResult(int id,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(id,permissions,grants);
        if(grants.length>0 && grants[0]==0)start();else finish();
    }
    @Override protected void onStop(){cancelled=true;super.onStop();if(!isFinishing())finish();}
    void copy(String name,File target)throws IOException{
        String[] sub=getAssets().list(name);
        if(sub!=null&&sub.length>0){
            if(!target.isDirectory()&&!target.mkdirs())throw new IOException();
            for(String child:sub)copy(name+"/"+child,new File(target,child));
        }else try(InputStream in=getAssets().open(name);OutputStream out=new FileOutputStream(target)){
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))>0)out.write(buf,0,n);
        }
    }
    synchronized static Model model(Listen a)throws IOException{
        if(cached==null){
            File dir=new File(a.getFilesDir(),DIR),ready=new File(dir,".ready");
            if(!ready.isFile()){a.copy(DIR,dir);ready.createNewFile();}
            cached=new Model(dir.getPath());
        }
        return cached;
    }
    void start(){
        new Thread(()->{
            try(Recognizer rec=new Recognizer(model(this),16000)){
                if(cancelled)return;
                int min=AudioRecord.getMinBufferSize(16000,16,2);
                AudioRecord audio=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,16,2,Math.max(min,16000));
                StringBuilder text=new StringBuilder();
                try{
                    audio.startRecording();
                    if(audio.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IOException();
                    runOnUiThread(()->{done.setEnabled(true);status.setText("离线识别中 · 请说话");});
                    short[] samples=new short[3200];
                    for(int n=0;!stop&&!cancelled&&n<16000*120;){
                        int len=audio.read(samples,0,samples.length);
                        if(len<=0)throw new IOException();
                        n+=len;
                        int peak=0;
                        for(int i=0;i<len;i++)peak=Math.max(peak,Math.abs(samples[i]));
                        final int volume=Math.min(100,peak/100);
                        runOnUiThread(()->level.setProgress(volume,true));
                        if(rec.acceptWaveForm(samples,len))text.append(new JSONObject(rec.getResult()).optString("text"));
                        String preview=text.toString()+new JSONObject(rec.getPartialResult()).optString("partial");
                        if(!preview.isEmpty())runOnUiThread(()->status.setText(preview.substring(Math.max(0,preview.length()-100))));
                    }
                }finally{audio.release();}
                if(cancelled)return;
                text.append(new JSONObject(rec.getFinalResult()).optString("text"));
                String result=text.toString().replaceAll("(?<=[一-龥]) +(?=[一-龥])","").trim();
                runOnUiThread(()->{
                    if(!cancelled)setResult(RESULT_OK,new Intent().putExtra("text",result));
                    finish();
                });
            }catch(Exception|LinkageError e){
                runOnUiThread(()->status.setText("无法加载模型或录音，请检查存储空间与麦克风权限"));
            }
        },"offline-asr").start();
    }
}
