package cn.fuxi.mpkg;
import android.util.Base64;
import java.io.*;
import java.nio.*;
import java.util.*;
import org.json.*;

final class Scene {
    final JSONArray models=new JSONArray(),scripts=new JSONArray();
    static String encode(byte[] data,int count){return Base64.encodeToString(data,0,count,Base64.NO_WRAP);}
    // MDLV0023 single-material, position/normal/tangent/UV vertex stream.
    // Cluster nearby vertices to keep the preview within a phone-sized budget.
    private static JSONObject model(RandomAccessFile f,long at,int size)throws Exception{
        if(size<120 || size>32*1024*1024)return null;
        byte[] bytes=new byte[size];f.seek(at);f.readFully(bytes);
        ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if(!new String(bytes,0,8).equals("MDLV0023") || b.getInt(17)!=1)return null;
        int start=21;
        while(start<size && bytes[start++]!=0){}
        int wide=b.getInt(start),length=b.getInt(start+32);
        if((wide!=0 && wide!=1)||b.getInt(start+28)!=15 || length<=0 || length%48!=0 || length>size-start-40)return null;
        int count=length/48;
        float radius=0;
        for(int i=0;i<6;i++)radius=Math.max(radius,Math.abs(b.getFloat(start+4+i*4)));
        if(!(radius>0 && radius<100000))return null;
        int[] grid=new int[32768],map=new int[count];
        ByteBuffer vertices=ByteBuffer.allocate(32768*24).order(ByteOrder.LITTLE_ENDIAN);
        b.position(start+36);
        for(int i=0;i<count;i++){
            int p=b.position(),key=0;
            for(int k=0;k<3;k++)key=key*32+Math.min(31,Math.max(0,(int)(16+16*b.getFloat()/radius)));
            if(grid[key]==0){
                grid[key]=vertices.position()/24+1;
                for(int k=0;k<6;k++){
                    float v=b.getFloat(p+k*4)/(k<3?radius:1);
                    if(!(Math.abs(v)<100))return null;
                    vertices.putFloat(v);
                }
            }
            map[i]=grid[key]-1;
            b.position(p+48);
        }
        int len=b.getInt(),stride=wide==1?4:2;
        if(len<=0 || len>b.remaining() || len%(3*stride)!=0)return null;
        ByteBuffer faces=ByteBuffer.allocate(600000).order(ByteOrder.LITTLE_ENDIAN);
        int[] tri=new int[3];
        for(int i=0;i<len;i+=3*stride){
            for(int j=0;j<3;j++)tri[j]=map[wide==1?b.getInt():b.getShort()&65535];
            if(tri[0]==tri[1]||tri[1]==tri[2]||tri[0]==tri[2])continue;
            for(int idx:tri)faces.putShort((short)idx);
        }
        if(faces.position()==0)return null;
        return new JSONObject().put("vertices",encode(vertices.array(),vertices.position()))
            .put("indices",encode(faces.array(),faces.position()));
    }
    private static JSONObject json(RandomAccessFile f,long base,MobilePack.Entry e)throws Exception{
        if(e==null||e.size>2097152)return null;
        byte[] b=new byte[e.size];f.seek(base+e.offset);f.readFully(b);
        return new JSONObject(new String(b,"UTF-8"));
    }
    static String skyName(RandomAccessFile f,List<MobilePack.Entry> entries,long base){
        try{
            Map<String,MobilePack.Entry> files=new HashMap<>();
            for(MobilePack.Entry e:entries)files.put(e.name,e);
            JSONArray objects=json(f,base,files.get("scene.json")).getJSONArray("objects");
            for(int i=0;i<objects.length();i++){
                JSONObject obj=objects.getJSONObject(i);
                MobilePack.Entry mesh=files.get(obj.optString("model"));
                if(mesh==null || obj.has("origin") || mesh.size<128)continue;
                JSONObject visible=obj.optJSONObject("visible");
                if(visible!=null && !visible.optBoolean("value",true))continue;
                f.seek(base+mesh.offset+21);
                ByteArrayOutputStream path=new ByteArrayOutputStream();
                for(int j=0;j<Math.min(mesh.size-21,512);j++){int c=f.read();if(c<=0)break;path.write(c);}
                JSONObject mat=json(f,base,files.get(path.toString("UTF-8")));
                if(mat==null)continue;
                String name=mat.getJSONArray("passes").getJSONObject(0).getJSONArray("textures").getString(0);
                return "materials/"+name+".tex";
            }
        }catch(Exception ignored){}
        return "";
    }
    void load(RandomAccessFile f,List<MobilePack.Entry> entries,long base){
        try{
            Map<String,MobilePack.Entry> files=new HashMap<>();
            for(MobilePack.Entry e:entries)files.put(e.name,e);
            MobilePack.Entry meta=files.get("scene.json");
            if(meta==null||meta.size>2097152)return;
            f.seek(base+meta.offset);
            byte[] raw=new byte[meta.size];f.readFully(raw);
            JSONArray objects=new JSONObject(new String(raw,"UTF-8")).getJSONArray("objects");
            long budget=48L*1024*1024;
            for(int i=0;i<objects.length() && models.length()<12;i++){
                JSONObject obj=objects.optJSONObject(i);
                if(obj==null)continue;
                JSONObject vis=obj.optJSONObject("visible");
                if(vis!=null && vis.optString("script").matches("(?s).*shared[.][a-zA-Z0-9_]+\\s*=[^=].*") && scripts.length()<16)
                    scripts.put(vis.getString("script"));
                MobilePack.Entry e=files.get(obj.optString("model"));
                if(e==null || e.size>budget || !obj.has("origin"))continue;
                budget-=e.size;
                try{
                    JSONObject m=model(f,base+e.offset,e.size);
                    if(m==null)continue;
                    for(String key:new String[]{"origin","angles","scale"})m.put(key,obj.opt(key));
                    models.put(m);
                }catch(Exception unsupported){/* Other mesh layouts are optional. */}
            }
        }catch(Exception unsupported){/* Still allow importing the background. */}
    }
}
