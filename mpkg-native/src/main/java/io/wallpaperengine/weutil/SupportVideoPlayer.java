package io.wallpaperengine.weutil;
import android.graphics.*;
import android.view.Surface;
import android.media.MediaPlayer;
import android.content.Context;
import java.io.*;
public class SupportVideoPlayer {
 private MediaPlayer player;
 private SurfaceTexture texture;
 private Surface surface;
 private volatile boolean pending;
 public void init(int tex){
    texture=new SurfaceTexture(tex);texture.setOnFrameAvailableListener(t->pending=true);surface=new Surface(texture);
 }
 public void startPlayback(Context c,String path,long off,long size){
    try {
      File f=new File(path).getCanonicalFile();
      if(!f.getPath().startsWith(c.getFilesDir().getCanonicalPath()+"/live/")||!f.getName().endsWith(".mpkg"))return;
      stop();
      try(FileInputStream in=new FileInputStream(f)){
        player=new MediaPlayer();player.setSurface(surface);player.setVolume(0,0);
        player.setDataSource(in.getFD(),off,size);player.prepare();player.start();
      }
    }catch(Exception e){stop();}
 }
 public void update(){if(pending&&texture!=null){pending=false;texture.updateTexImage();}}
 public void stop(){if(player!=null){player.release();player=null;}}
 public void release(){stop();if(surface!=null)surface.release();if(texture!=null)texture.release();texture=null;surface=null;}
 public void pause(){if(player!=null)player.pause();}
 public void play(){if(player!=null)player.start();}
 public int getCurrentPosition(){return player!=null?player.getCurrentPosition():0;}
 public int getDuration(){return player!=null?player.getDuration():0;}
 public Point getVideoDimensions(){return player==null?new Point():new Point(player.getVideoWidth(),player.getVideoHeight());}
 public boolean isPlaying(){return player!=null&&player.isPlaying();}
 public void setCurrentPosition(long t){if(player!=null)player.seekTo((int)t);}
 public void setLoop(boolean b){if(player!=null)player.setLooping(b);}
 public void setPlaybackRate(float v){if(player!=null&&v>0)try{player.setPlaybackParams(player.getPlaybackParams().setSpeed(v));}catch(Exception ignored){}}
}
