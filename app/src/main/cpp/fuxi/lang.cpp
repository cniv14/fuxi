// FXL1 character decoder. Eval uses raw logits, never a chat template.
#ifndef FXL_DESKTOP
#include <jni.h>
#endif
#include <vector>
#include <array>
#include <cmath>
#include <algorithm>
#include <cstring>
#include <cstdint>
#include <memory>
#include <stdexcept>
#ifdef __aarch64__
#include <arm_neon.h>
#endif
namespace {
constexpr int D=192,T=144,L=6;
float dot(const float* a,const float* b,int n){
#ifdef __aarch64__
    float32x4_t x=vdupq_n_f32(0),y=x;
    for(int i=0;i<n;i+=8){
        x=vfmaq_f32(x,vld1q_f32(a+i),vld1q_f32(b+i));
        y=vfmaq_f32(y,vld1q_f32(a+i+4),vld1q_f32(b+i+4));
    }
    return vaddvq_f32(vaddq_f32(x,y));
#else
    float s=0;for(int i=0;i<n;i++)s+=a[i]*b[i];return s;
#endif
}
struct Decoder {
    int vocab,window;
    float hidden[D];
    std::vector<float> w;
    int prev[T]{},cached=0;
    float k[L][T][D],v[L][T][D];
    Decoder(const uint8_t* data,size_t len){
        int header[5]; if(len<20)throw std::runtime_error("header");
        memcpy(header,data,20);vocab=header[1];window=header[3];
        if(memcmp(header,"FXL1",4)||vocab<64||vocab>16384||header[2]!=D||(window!=32 && window!=T)||header[4]!=L)throw std::runtime_error("format");
        size_t count=(2*vocab+window)*D+L*(10*D*D+4*D)+2*D;
        if(len!=20+vocab*2+count*4)throw std::runtime_error("size");
        w.resize(count);memcpy(w.data(),data+20+vocab*2,count*4);
        for(float x:w)if(!std::isfinite(x)||std::abs(x)>128)throw std::runtime_error("weights");
    }
    void eval(const int* ids,int n,float* logits){
        int start=0;
        while(start<cached && start<n-1 && prev[start]==ids[start])++start;
        float x[D],h[D],q[D*3],a[D],u[D*3],b[D];
        const float* p=nullptr;
        auto linear=[&](const float* input,int width,float* out,int rows){
            for(int j=0;j<rows;j++,p+=width)out[j]=dot(input,p,width);
        };
        auto norm=[&](){
            float mean=0,var=0;
            for(float f:x)mean+=f;mean/=D;
            for(float f:x)var+=(f-mean)*(f-mean);
            float inv=1/std::sqrt(var/D+1e-5f);
            for(int i=0;i<D;i++)h[i]=(x[i]-mean)*inv*p[i]+p[i+D];
            p+=2*D;
        };
        for(int t=start;t<n;t++){
            for(int j=0;j<D;j++)x[j]=w[ids[t]*D+j]+w[(vocab+t)*D+j];
            p=w.data()+(vocab+window)*D;
            for(int l=0;l<L;l++){
                norm();linear(h,D,q,D*3);
                memcpy(k[l][t],q+D,sizeof(x));memcpy(v[l][t],q+2*D,sizeof(x));
                for(int r=0;r<D;r+=32){
                    float scores[T],peak=-INFINITY,z=0;
                    for(int j=0;j<=t;j++){
                        scores[j]=dot(q+r,k[l][j]+r,32)*0.1767766953f;
                        peak=std::max(peak,scores[j]);
                    }
                    for(int j=0;j<=t;j++)z+=(scores[j]=std::exp(scores[j]-peak));
                    std::fill(a+r,a+r+32,0.f);
                    for(int j=0;j<=t;j++)for(int i=r;i<r+32;i++)a[i]+=scores[j]/z*v[l][j][i];
                }
                linear(a,D,b,D);
                for(int i=0;i<D;i++)x[i]+=b[i];
                norm();linear(h,D,u,D*3);
                for(float& f:u)f=std::max(0.f,f);
                linear(u,D*3,b,D);
                for(int i=0;i<D;i++)x[i]+=b[i];
            }
        }
        norm();memcpy(hidden,h,sizeof(h));linear(h,D,logits,vocab);
        cached=n;memcpy(prev,ids,n*sizeof(int));
    }

    // One online pass. Only the output projection changes; the KV state remains valid.
    int adapt(uint8_t* data,const uint16_t* text,size_t length,int budget){
        std::vector<int> ids(65536,3);
        for(int i=4;i<vocab;++i){
            uint16_t c;memcpy(&c,data+20+i*2,2);
            ids[c]=i;
        }
        std::vector<float> z(vocab);
        auto head=w.data()+w.size()-vocab*D;
        auto initial=data+20+2*vocab+4*(head-w.data());
        int steps=0,len=1,input[T]={1};
        for(size_t i=0;i<length && steps<budget;i++){
            auto c=text[i];
            if(c=='\n'||c=='\r'){len=1;continue;}
            if(c>='A'&&c<='Z')c+=32;
            int target=ids[c];
            if(len>=window){
                int carry=window/2;
                memmove(input+1,input+len-carry,carry*sizeof(int));len=1+carry;
            }
            if(len>1 && target>=4){
                eval(input,len,z.data());
                const float high=*std::max_element(z.begin(),z.end());
                float sum=0;
                for(float& f:z)sum+=(f=std::exp(f-high));
                for(int j=0;j<vocab;j++){
                    float grad=(j==target?1.f:0.f)-z[j]/sum;
                    if(std::abs(grad)<.0001f)continue;
                    for(int k=0;k<D;k++){
                        int index=j*D+k;float base;
                        memcpy(&base,initial+index*4,4);
                        head[index]=std::clamp(head[index]+.003f*grad*hidden[k],base-.045f,base+.045f);
                    }
                }
                steps++;
            }
            input[len++]=target;
        }
        if(steps>0)memcpy(initial,head,vocab*D*4);
        return steps;
    }
};
}
#ifndef FXL_DESKTOP
extern "C" JNIEXPORT jint JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_adaptNative(JNIEnv* e,jobject,jobject buf,jstring sample){
    auto p=static_cast<uint8_t*>(e->GetDirectBufferAddress(buf));
    auto size=e->GetDirectBufferCapacity(buf);
    if(!p||size<20||!sample)return 0;
    int n=e->GetStringLength(sample);
    if(n>32768)return 0;
    try {
        auto model=std::make_unique<Decoder>(p,size);
        std::vector<uint16_t> text(n);
        e->GetStringRegion(sample,0,n,text.data());
        if(e->ExceptionCheck())return 0;
        return model->adapt(p,text.data(),text.size(),2048);
    }catch(...){return 0;}
}
extern "C" JNIEXPORT jlong JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_openNative(JNIEnv* e,jobject,jobject buf){
    auto p=static_cast<uint8_t*>(e->GetDirectBufferAddress(buf));
    auto size=e->GetDirectBufferCapacity(buf);
    if(!p||size<20)return 0;
    try{return reinterpret_cast<jlong>(new Decoder(p,size));}catch(...){return 0;}
}
extern "C" JNIEXPORT void JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_closeNative(JNIEnv*,jobject,jlong handle){
    delete reinterpret_cast<Decoder*>(handle);
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_logitsNative(JNIEnv* e,jobject,jlong handle,jintArray ids){
    auto* model=reinterpret_cast<Decoder*>(handle);int n=e->GetArrayLength(ids);
    if(!model||n<1||n>model->window)return nullptr;
    int input[T];e->GetIntArrayRegion(ids,0,n,input);
    for(int i=0;i<n;i++)if(input[i]<0||input[i]>=model->vocab)return nullptr;
    auto out=e->NewFloatArray(model->vocab);if(!out)return nullptr;
    auto* z=e->GetFloatArrayElements(out,nullptr);if(!z)return nullptr;
    model->eval(input,n,z);e->ReleaseFloatArrayElements(out,z,0);return out;
}

#endif

