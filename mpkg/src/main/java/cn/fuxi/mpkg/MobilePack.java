package cn.fuxi.mpkg;

import java.io.*;
import java.util.*;
import java.util.zip.*;

final class MobilePack {
    static final int LIMIT=128*1024*1024;
    static int number(RandomAccessFile f) throws IOException {
        return Integer.reverseBytes(f.readInt());
    }
    static String text(RandomAccessFile f) throws IOException {
        int n=number(f);
        if(n<1 || n>1024)throw new IOException("无效文件名");
        byte[] b=new byte[n];
        f.readFully(b);
        return new String(b,"UTF-8").trim().replace((char)92,'/');
    }
    static final class Entry {
        String name;
        int offset,size;
        Entry(RandomAccessFile f) throws IOException {
            name=text(f);
            offset=number(f);
            size=number(f);
            if(name.isEmpty() || name.startsWith("/") || name.contains(":") ||
                Arrays.asList(name.split("/")).contains("..") || offset<0 || size<0)
                throw new IOException("资源路径或长度无效");
        }
    }
    static boolean convert(File input,File result,Scene scene) throws IOException {
        try(RandomAccessFile f=new RandomAccessFile(input,"r")){
            if(!text(f).matches("PKGM[0-9]{4}"))throw new IOException("请选择 Wallpaper Engine 导出的 .mpkg 文件");
            int n=number(f);
            if(n<1 || n>4096)throw new IOException("资源数量超限");
            List<Entry> entries=new ArrayList<>();
            long total=0;
            for(int i=0;i<n;i++){
                Entry e=new Entry(f);
                total+=e.size;
                if(total>LIMIT)throw new IOException("素材超过 128 MiB");
                entries.add(e);
            }
            long base=f.getFilePointer();
            for(Entry e:entries)if(base+e.offset+e.size>f.length())throw new IOException("资源不完整");
            // A mobile video can be wrapped inside an uncompressed TEX payload.
            byte[] buffer=new byte[65536];
            Entry video=null;
            int start=0;
            for(Entry e:entries){
                if(!e.name.toLowerCase(Locale.ROOT).endsWith(".tex"))continue;
                f.seek(base+e.offset);
                int len=Math.min(buffer.length,e.size);
                f.readFully(buffer,0,len);
                for(int k=4;k+8<len;k++){
                    if(buffer[k]=='f' && buffer[k+1]=='t' && buffer[k+2]=='y' && buffer[k+3]=='p'){
                        int size=java.nio.ByteBuffer.wrap(buffer,k-4,4).getInt();
                        if(size<16 || size>256 || size>e.size-k+4)continue;
                        if(video==null || video.size<e.size){video=e;start=k-4;}
                        break;
                    }
                }
            }
            if(video==null){
                String preferred=Scene.skyName(f,entries,base);
                Entry sky=null;
                int best=0;
                for(Entry e:entries){
                    if(e.size<91 || e.size>16777216 || !e.name.toLowerCase(Locale.ROOT).endsWith(".tex"))continue;
                    f.seek(base+e.offset);
                    f.readFully(buffer,0,91);
                    int area=MobileSky.area(buffer);
                    if(area<65536)continue;
                    if(e.name.equalsIgnoreCase(preferred)){sky=e;break;}
                    if(area>best || area==best && e.size>sky.size){sky=e;best=area;}
                }
                if(sky!=null){
                    f.seek(base+sky.offset);
                    byte[] tex=new byte[sky.size];
                    f.readFully(tex);
                    MobileSky.render(tex,result);
                    scene.load(f,entries,base);
                    return true;
                }
            }
            if(video!=null){
                video.name="wall.mp4";
                video.offset+=start;
                video.size-=start;
                entries=Collections.singletonList(video);
            }
            try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(result)))){
                out.setLevel(0);
                for(Entry e:entries){
                    if(e.size==0)continue;
                    f.seek(base+e.offset);
                    out.putNextEntry(new ZipEntry(e.name));
                    for(int left=e.size;left>0;){
                        int len=Math.min(buffer.length,left);
                        f.readFully(buffer,0,len);
                        out.write(buffer,0,len);
                        left-=len;
                    }
                    out.closeEntry();
                }
            }
            if(result.length()>LIMIT)throw new IOException("转换后超过 128 MiB");
            return false;
        }
    }
}
