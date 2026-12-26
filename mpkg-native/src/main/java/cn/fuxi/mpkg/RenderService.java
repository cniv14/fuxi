package cn.fuxi.mpkg;
import android.app.Service;
import android.content.Intent;
import android.os.*;
import android.view.Surface;
import java.io.*;
import java.util.HashMap;
public final class RenderService extends Service {
 private final HashMap<String,Engine> sessions=new HashMap<>();
 private final Messenger control=new Messenger(new Handler(Looper.getMainLooper(),m->{
    Bundle b=m.getData();
    String token=b.getString("token","");
    Engine old=sessions.remove(token);
    if(old!=null)old.close();
    if(m.what!=1)return true;
    Surface s=b.getParcelable("surface");
    if(s==null)return true;
    String key=b.getString("id","");
    File f=new File(getFilesDir(),"live/"+key+".mpkg");
    if(!key.matches("[a-f0-9-]{36}")||!f.isFile()||f.length()>134217728L||sessions.size()>=3){s.release();return true;}
    Messenger reply=m.replyTo;
    if(reply!=null){
        Bundle crop=new Bundle();crop.putString("token",token);
        try(DataInputStream input=new DataInputStream(new FileInputStream(new File(f.getParentFile(),key+".view")))){
            crop.putFloat("cx",input.readFloat());crop.putFloat("cy",input.readFloat());crop.putFloat("zoom",input.readFloat());
        }catch(IOException ignored){}
        Message response=Message.obtain(null,3);response.setData(crop);
        try{reply.send(response);}catch(RemoteException ignored){}
    }
    sessions.put(token,new Engine(this,f,s,()->{},()->{
        if(reply!=null)try{Message err=Message.obtain(null,4);err.getData().putString("token",token);reply.send(err);}catch(RemoteException ignored){}
    }));return true;
 }));
 public IBinder onBind(Intent in){return control.getBinder();}
 public void onDestroy(){for(Engine e:sessions.values())e.close();sessions.clear();super.onDestroy();}
}
