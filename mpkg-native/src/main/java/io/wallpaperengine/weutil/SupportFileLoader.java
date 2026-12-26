package io.wallpaperengine.weutil;
import android.content.Context;
import android.graphics.*;
import java.nio.*;
public class SupportFileLoader {
 public static volatile android.content.res.AssetManager assets;
 public static class BitmapFileResponse {
    public int w,h;public byte[] data;
    public int getW(){return w;} public int getH(){return h;} public byte[] getData(){return data;}
    public void setW(int v){w=v;}public void setH(int v){h=v;}public void setData(byte[] v){data=v;}
 }
 public static boolean isUriValid(String name, Context context){return false;}
 public static String getUriFileExtension(String name,Context context){return "";}
 public static byte[] loadDataFromUri(String name,Context context){return null;}
 public static BitmapFileResponse loadBitmapFromUri(String name,Context context){return null;}
 public static BitmapFileResponse loadBitmapFromVFS(String name,int w,int h){
    if(name==null || name.contains(".."))return null;
    try(java.io.InputStream input=assets.open(name)){
      Bitmap b=BitmapFactory.decodeStream(input);
      if(b==null)return null;
      if(w>0&&h>0&&w<=4096&&h<=4096)b=Bitmap.createScaledBitmap(b,w,h,true);
      BitmapFileResponse res=new BitmapFileResponse();
      res.w=b.getWidth();res.h=b.getHeight();res.data=new byte[b.getByteCount()];
      b.copyPixelsToBuffer(ByteBuffer.wrap(res.data));b.recycle();return res;
    }catch(Exception ex){return null;}
 }
}
