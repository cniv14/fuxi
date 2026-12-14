// Optional GLES 3.1 backend for the 32-unit Student / FuxiLang network.
// Each workgroup computes one sentence. Features remain on the CPU.
#include <jni.h>
#include <EGL/egl.h>
#include <GLES3/gl31.h>
#include <cmath>
#include <mutex>
#include <vector>

namespace {
constexpr char source[] = R"(#version 310 es
precision highp float;
layout(local_size_x=32) in;
layout(std430,binding=0) readonly buffer InputData { float x[]; };
layout(std430,binding=1) readonly buffer Weights { float w[]; };
layout(std430,binding=2) readonly buffer Params { float bv[]; };
layout(std430,binding=3) writeonly buffer Scores { float y[]; };
uniform uint width;
shared float part[32];
void main() {
    uint i=gl_WorkGroupID.x;
    uint k=gl_LocalInvocationID.x;
    float a=bv[k];
    for(uint j=0u;j<width;++j) a+=w[j*32u+k]*x[i*width+j];
    part[k]=tanh(a)*bv[32u+k];
    barrier();
    if(k==0u) {
        float sum=0.0;
        for(int t=0;t<32;t++) sum+=part[t];
        y[i]=sum;
    }
})";

std::mutex lock;
EGLDisplay display=EGL_NO_DISPLAY;
EGLContext context=EGL_NO_CONTEXT;
EGLSurface surface=EGL_NO_SURFACE;
GLuint program=0;
bool unavailable=false;

void release() {
    if(display!=EGL_NO_DISPLAY) {
        if(context!=EGL_NO_CONTEXT) eglDestroyContext(display,context);
        if(surface!=EGL_NO_SURFACE) eglDestroySurface(display,surface);
        // EGL_DEFAULT_DISPLAY may also be used by Android's UI renderer.
        context=EGL_NO_CONTEXT;
        surface=EGL_NO_SURFACE;
        program=0;
    }
}

bool bind() {
    if(eglGetCurrentContext()!=EGL_NO_CONTEXT) return false;
    if(context==EGL_NO_CONTEXT) {
        display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if(!eglInitialize(display,nullptr,nullptr)) return false;
        const EGLint configAttrs[]={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES3_BIT,EGL_NONE};
        EGLConfig config;
        EGLint count=0;
        if(!eglChooseConfig(display,configAttrs,&config,1,&count) || !count) return false;
        const EGLint dims[]={EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE};
        surface=eglCreatePbufferSurface(display,config,dims);
        const EGLint attrs[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE};
        context=eglCreateContext(display,config,EGL_NO_CONTEXT,attrs);
    }
    return context!=EGL_NO_CONTEXT && surface!=EGL_NO_SURFACE &&
           eglMakeCurrent(display,surface,surface,context);
}

bool run(const std::vector<float>& data, const std::vector<float>& weights, const float* params,
         std::vector<float>& result) {
    if(!program) {
        const char* code=source;
        GLuint shader=glCreateShader(GL_COMPUTE_SHADER);
        if(!shader) return false;
        glShaderSource(shader,1,&code,nullptr);
        glCompileShader(shader);
        program=glCreateProgram();
        glAttachShader(program,shader);
        glLinkProgram(program);
        glDeleteShader(shader);
        GLint valid=0;
        glGetProgramiv(program,GL_LINK_STATUS,&valid);
        if(!valid) return false;
    }
    glUseProgram(program);
    glUniform1ui(glGetUniformLocation(program,"width"),weights.size()/32);
    GLuint ids[4]={};
    glGenBuffers(4,ids);
    auto upload=[&](GLuint index,size_t length,const float* ptr) {
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,ids[index]);
        glBufferData(GL_SHADER_STORAGE_BUFFER,length*sizeof(float),ptr,GL_DYNAMIC_COPY);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,index,ids[index]);
    };
    upload(0,data.size(),data.data());
    upload(1,weights.size(),weights.data());
    upload(2,64,params);
    upload(3,result.size(),nullptr);
    glDispatchCompute(result.size(),1,1);
    glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
    auto* scores=static_cast<float*>(glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,
        result.size()*sizeof(float),GL_MAP_READ_BIT));
    bool ok=scores!=nullptr;
    if(scores) {
        for(size_t i=0;i<result.size();++i) {
            result[i]=scores[i];
            ok=ok && std::isfinite(result[i]);
        }
        if(!glUnmapBuffer(GL_SHADER_STORAGE_BUFFER)) ok=false;
    }
    glDeleteBuffers(4,ids);
    return ok && glGetError()==GL_NO_ERROR;
}
}

extern "C" JNIEXPORT void JNICALL
Java_cn_fuxi_input_fuxi_FuxiEngine_releaseGpu(JNIEnv*,jobject) {
    std::lock_guard<std::mutex> guard(lock);
    release();
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_cn_fuxi_input_fuxi_Student_compute(JNIEnv* env,jobject,jfloatArray x,jfloatArray w,jfloatArray b,jfloatArray v) {
    std::lock_guard<std::mutex> guard(lock);
    if(unavailable) return nullptr;
    int width=env->GetArrayLength(w)/32;
    int len=env->GetArrayLength(x);
    if((width!=72 && width!=84) || len%width || len/width>8 || env->GetArrayLength(b)!=32 ||
       env->GetArrayLength(v)!=32) return nullptr;
    std::vector<float> data(len),weights(width*32),result(len/width);
    float params[64];
    env->GetFloatArrayRegion(x,0,len,data.data());
    env->GetFloatArrayRegion(w,0,width*32,weights.data());
    env->GetFloatArrayRegion(b,0,32,params);
    env->GetFloatArrayRegion(v,0,32,params+32);
    bool ok=bind();
    if(ok) {
        ok=run(data,weights,params,result);
        eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
    }
    if(!ok) { release(); unavailable=true; return nullptr; }
    auto out=env->NewFloatArray(result.size());
    if(out) env->SetFloatArrayRegion(out,0,result.size(),result.data());
    return out;
}
