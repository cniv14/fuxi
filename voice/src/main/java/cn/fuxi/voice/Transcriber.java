package cn.fuxi.voice;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.json.JSONObject;

public final class Transcriber extends ContentProvider {
    static final String DIR="vosk-model-small-cn-0.22";
    static Model cached;
    @Override public boolean onCreate(){return true;}
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){return null;}
    @Override public String getType(Uri uri){return null;}
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues v,String where,String[] args){throw new UnsupportedOperationException();}

    void copy(String name,File target)throws IOException{
        String[] sub=getContext().getAssets().list(name);
        if(sub!=null&&sub.length>0){
            if(!target.isDirectory()&&!target.mkdirs())throw new IOException();
            for(String child:sub)copy(name+"/"+child,new File(target,child));
        }else try(InputStream in=getContext().getAssets().open(name);OutputStream out=new FileOutputStream(target)){
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))>0)out.write(buf,0,n);
        }
    }
    synchronized static Model model(Transcriber a)throws IOException{
        if(cached==null){
            File dir=new File(a.getContext().getFilesDir(),DIR),ready=new File(dir,".ready");
            if(!ready.isFile()){a.copy(DIR,dir);ready.createNewFile();}
            cached=new Model(dir.getPath());
        }
        return cached;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException {
        if(!"cn.fuxi".equals(getCallingPackage()) || !"rw".equals(mode) || !"/pcm16".equals(uri.getPath()))
            throw new SecurityException();
        try {
            ParcelFileDescriptor[] sockets=ParcelFileDescriptor.createSocketPair();
            new Thread(()->recognize(sockets[1]),"offline-asr").start();
            return sockets[0];
        } catch(IOException e){throw new FileNotFoundException();}
    }
    // Framed PCM in, UTF-8 out. No recording permission or persistent audio.
    private void recognize(ParcelFileDescriptor socket){
        try(ParcelFileDescriptor fd=socket;
            DataInputStream in=new DataInputStream(new FileInputStream(fd.getFileDescriptor()));
            DataOutputStream out=new DataOutputStream(new FileOutputStream(fd.getFileDescriptor()))){
            int left=in.readInt();
            if(left<6400 || left>3840000 || (left&1)!=0)return;
            StringBuilder text=new StringBuilder();
            try(Recognizer rec=new Recognizer(model(this),16000)){
                byte[] samples=new byte[6400];
                while(left>0){
                    int n=Math.min(left,samples.length);
                    in.readFully(samples,0,n);
                    left-=n;
                    if(rec.acceptWaveForm(samples,n))text.append(new JSONObject(rec.getResult()).optString("text"));
                }
                text.append(new JSONObject(rec.getFinalResult()).optString("text"));
            }
            byte[] data=text.toString().replaceAll("(?<=[一-龥]) +(?=[一-龥])","").trim().getBytes("UTF-8");
            out.writeInt(data.length);
            out.write(data);
        }catch(Exception|LinkageError ignored){/* EOF signals failure to the IME. */}
    }
}
