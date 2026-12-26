package cn.fuxi.mpkg;
import android.graphics.Bitmap;
import android.opengl.*;
import java.io.*;
import java.nio.*;
import static android.opengl.EGL14.*;
import static android.opengl.GLES30.*;

final class MobileSky {
    static int area(byte[] header){
        if(header.length<91 || !new String(header,0,8).equals("TEXV0005"))return 0;
        String version=new String(header,46,8);
        if(!version.equals("TEXB0004") && !version.equals("TEXB0003"))return 0;
        int off=version.endsWith("3")?67:71;
        ByteBuffer b=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int w=b.getInt(off),h=b.getInt(off+4);
        if(w<4 || w>4096 || h<4 || h>4096 || w%4!=0 || h%4!=0 || w*h>8388608)return 0;
        return b.getInt(18)==5 && b.getInt(59)==-1 && (off==67 || b.getInt(63)==0)
            && b.getInt(off+12)==w*h ? w*h:0;
    }
    static byte[] normalize(byte[] src)throws IOException{
        check(area(src)>0);
        if(src[53]=='4')return src;
        byte[] out=new byte[src.length+4];
        System.arraycopy(src,0,out,0,63);
        System.arraycopy(src,63,out,67,src.length-63);
        out[53]='4';
        return out;
    }
    static void check(boolean ok) throws IOException {
        if(!ok)throw new IOException("全景纹理无效或设备不支持 ETC2");
    }
    static int run(ByteBuffer src,int length)throws IOException{
        if(length==15){
            int value;
            do{
                value=src.get()&255;
                length+=value;
                check(length<=8388608);
            }while(value==255);
        }
        return length;
    }
    static ByteBuffer blocks(byte[] data)throws IOException{
        ByteBuffer src=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int size=src.getInt(83),count=src.getInt(87);
        check(count>0 && count<=data.length-91);
        src.position(91);src.limit(91+count);
        ByteBuffer result=ByteBuffer.allocateDirect(size);
        if(src.getInt(79)==0){
            check(size==count);
            result.put(src);
        }else{
            byte[] out=new byte[size];
            int n=0;
            while(src.hasRemaining()){
                int token=src.get()&255;
                int literals=run(src,token>>4);
                check(literals<=out.length-n);
                src.get(out,n,literals);
                n+=literals;
                if(!src.hasRemaining())break;
                int offset=src.getShort()&65535;
                int length=4+run(src,token&15);
                check(offset>0 && offset<=n && length<=out.length-n);
                for(int i=0;i<length;i++,n++)out[n]=out[n-offset];
            }
            check(n==size);
            result.put(out);
        }
        result.flip();
        return result;
    }
    static int shader(int kind,String text)throws IOException{
        int shader=glCreateShader(kind);
        glShaderSource(shader,"#version 300 es\n"+text);
        glCompileShader(shader);
        int[] ok=new int[1];
        glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0);
        check(ok[0]!=0);
        return shader;
    }
    static void render(byte[] data,File output)throws IOException{
        data=normalize(data);
        try { renderGL(data,output); }
        catch(IOException unsupported){
            // ES 2 devices can still decode the ETC1-compatible RGB subset.
            int w=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(71);
            int h=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(75);
            ByteBuffer all=blocks(data),rgb=ByteBuffer.allocateDirect(w*h/2);
            while(all.hasRemaining()){all.getLong();rgb.putLong(all.getLong());}
            rgb.flip();
            ByteBuffer pixels=ByteBuffer.allocateDirect(w*h*2).order(ByteOrder.nativeOrder());
            ETC1.decodeImage(rgb,pixels,w,h,2,w*2);
            pixels.rewind();
            Bitmap original=Bitmap.createBitmap(w,h,Bitmap.Config.RGB_565);
            original.copyPixelsFromBuffer(pixels);
            int width=Math.max(1,w*2048/Math.max(2048,Math.max(w,h)));
            Bitmap bitmap=Bitmap.createScaledBitmap(original,width,Math.max(1,h*width/w),true);
            try(FileOutputStream out=new FileOutputStream(output)){
                check(bitmap.compress(Bitmap.CompressFormat.JPEG,94,out));
            }finally{bitmap.recycle();original.recycle();}
        }
    }
    private static void renderGL(byte[] data,File output)throws IOException{
        int w=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(71);
        int h=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(75);
        int width=Math.max(1,w*2048/Math.max(2048,Math.max(w,h))),height=Math.max(1,h*width/w);
        ByteBuffer texture=blocks(data);
        EGLDisplay display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        int[] v=new int[2];
        check(eglInitialize(display,v,0,v,1));
        EGLContext context=EGL_NO_CONTEXT;
        EGLSurface surface=EGL_NO_SURFACE;
        try{
            EGLConfig[] configs=new EGLConfig[1];
            check(eglChooseConfig(display,new int[]{EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,64,
                EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_NONE},0,configs,0,1,v,0) && v[0]>0);
            context=eglCreateContext(display,configs[0],EGL_NO_CONTEXT,new int[]{EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},0);
            surface=eglCreatePbufferSurface(display,configs[0],new int[]{EGL_WIDTH,width,EGL_HEIGHT,height,EGL_NONE},0);
            check(eglMakeCurrent(display,surface,surface,context));
            glGenTextures(1,v,0);glBindTexture(GL_TEXTURE_2D,v[0]);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
            glCompressedTexImage2D(GL_TEXTURE_2D,0,GL_COMPRESSED_RGBA8_ETC2_EAC,w,h,0,texture.remaining(),texture);
            check(glGetError()==GL_NO_ERROR);
            int program=glCreateProgram();
            glAttachShader(program,shader(GL_VERTEX_SHADER,"out vec2 uv;void main(){uv=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(2.0*uv-1.0,0.,1.);}"));
            glAttachShader(program,shader(GL_FRAGMENT_SHADER,"precision highp float;in vec2 uv;uniform sampler2D tex;out vec4 frag;void main(){frag=vec4(texture(tex,uv).rgb,1.);}"));
            glLinkProgram(program);glGetProgramiv(program,GL_LINK_STATUS,v,0);check(v[0]!=0);
            glUseProgram(program);glViewport(0,0,width,height);glDrawArrays(GL_TRIANGLES,0,3);
            ByteBuffer pixels=ByteBuffer.allocateDirect(width*height*4);
            glReadPixels(0,0,width,height,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
            check(glGetError()==GL_NO_ERROR);
            Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            try(FileOutputStream stream=new FileOutputStream(output)){
                bitmap.copyPixelsFromBuffer(pixels);
                check(bitmap.compress(Bitmap.CompressFormat.JPEG,95,stream));
            }finally{bitmap.recycle();}
        }finally{
            eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
            if(surface!=EGL_NO_SURFACE)eglDestroySurface(display,surface);
            if(context!=EGL_NO_CONTEXT)eglDestroyContext(display,context);
            eglTerminate(display);
        }
    }
}
