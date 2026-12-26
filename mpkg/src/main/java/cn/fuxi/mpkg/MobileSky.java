package cn.fuxi.mpkg;
import android.graphics.Bitmap;
import android.opengl.*;
import java.io.*;
import java.nio.*;
import static android.opengl.EGL14.*;
import static android.opengl.GLES30.*;

final class MobileSky {
    static boolean accepts(byte[] src){
        ByteBuffer b=ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN);
        int w=b.getInt(71),h=b.getInt(75);
        return new String(src,0,8).equals("TEXV0005") && new String(src,46,8).equals("TEXB0004")
            && b.getInt(18)==5 && b.getInt(59)==-1 && b.getInt(63)==0
            && w>=1024 && w<=4096 && h==w/2 && w%8==0 && b.getInt(83)==w*h;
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
        try { renderGL(data,output); }
        catch(IOException unsupported){
            // ES 2 devices can still decode the ETC1-compatible RGB subset.
            int w=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(71);
            ByteBuffer all=blocks(data),rgb=ByteBuffer.allocateDirect(w*w/4);
            while(all.hasRemaining()){all.getLong();rgb.putLong(all.getLong());}
            rgb.flip();
            ByteBuffer pixels=ByteBuffer.allocateDirect(w*w).order(ByteOrder.nativeOrder());
            ETC1.decodeImage(rgb,pixels,w,w/2,2,w*2);
            pixels.rewind();
            Bitmap original=Bitmap.createBitmap(w,w/2,Bitmap.Config.RGB_565);
            original.copyPixelsFromBuffer(pixels);
            int width=Math.min(2048,w);
            Bitmap bitmap=Bitmap.createScaledBitmap(original,width,width/2,true);
            try(FileOutputStream out=new FileOutputStream(output)){
                check(bitmap.compress(Bitmap.CompressFormat.JPEG,94,out));
            }finally{bitmap.recycle();original.recycle();}
        }
    }
    private static void renderGL(byte[] data,File output)throws IOException{
        int w=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(71);
        int width=Math.min(w,2048),height=width/2;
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
            glCompressedTexImage2D(GL_TEXTURE_2D,0,GL_COMPRESSED_RGBA8_ETC2_EAC,w,w/2,0,texture.remaining(),texture);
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
