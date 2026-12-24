// Small premultiplied RGBA mesh renderer. Only loaded by the isolated pet service.
#include <jni.h>
#include <android/bitmap.h>
#include <algorithm>
#include <vector>
#include <cmath>
#include <cstring>
#include <cstdlib>
#include "PurismCore.h"
using namespace std;
// Keep conversions in integer registers for Android 11 ARM translation.
static inline float scalar(int x){__asm__("" : "+r"(x));return float(x);}
struct Image {
    int w,h,stride;
    unsigned char *pixels;
};
struct Pet {
    void *raw=nullptr,*mem=nullptr;
    csmModel *m=nullptr;
    vector<vector<unsigned char>> storage;
    vector<Image> atlas;
    vector<int> order;
    vector<unsigned char> mask;
    float x0=0,y0=0,scale=0;
    ~Pet(){free(raw);free(mem);}
    bool load(JNIEnv* e,jbyteArray data,jobjectArray images){
        int len=e->GetArrayLength(data);
        if(len<128||len>16777216||posix_memalign(&raw,64,len))return false;
        e->GetByteArrayRegion(data,0,len,(jbyte*)raw);
        if(!csmHasMocConsistency(raw,len))return false;
        auto moc=csmReviveMocInPlace(raw,len);
        if(!moc)return false;
        auto size=csmGetSizeofModel(moc);
        if(!size||size>67108864||posix_memalign(&mem,64,size))return false;
        m=csmInitializeModelInPlace(moc,mem,size);
        if(!m||csmGetDrawableCount(m)>4096||csmGetParameterCount(m)>4096)return false;
        for(int i=0;i<e->GetArrayLength(images);i++){
            jobject b=e->GetObjectArrayElement(images,i);
            AndroidBitmapInfo info{}; void *p=nullptr;
            if(AndroidBitmap_getInfo(e,b,&info)||info.format!=ANDROID_BITMAP_FORMAT_RGBA_8888||
               AndroidBitmap_lockPixels(e,b,&p))return false;
            storage.emplace_back((unsigned char*)p,(unsigned char*)p+info.stride*info.height);
            atlas.push_back({int(info.width),int(info.height),int(info.stride),storage.back().data()});
            AndroidBitmap_unlockPixels(e,b);
            e->DeleteLocalRef(b);
        }
        for(int i=0;i<csmGetDrawableCount(m);i++) order.push_back(i);
        return !order.empty();
    }
    void mesh(int i,Image out,bool stencil,bool clipped){
        if(i<0||i>=int(order.size()))return;
        int ti=csmGetDrawableTextureIndices(m)[i];
        if(ti<0||ti>=int(atlas.size()))return;
        auto tex=atlas[ti];
        auto xy=csmGetDrawableVertexPositions(m)[i],uv=csmGetDrawableVertexUvs(m)[i];
        auto idx=csmGetDrawableIndices(m)[i];
        int flags=csmGetDrawableConstantFlags(m)[i],n=csmGetDrawableVertexCounts(m)[i];
        float alpha=clamp(csmGetDrawableOpacities(m)[i],0.f,1.f);
        if(!(alpha>0))return;
        auto point=[&](int j){return csmVector2{(xy[j].X-x0)*scale+scalar(out.w)*.5f,(y0-xy[j].Y)*scale+scalar(out.h)*.5f};};
        for(int j=0;j+2<csmGetDrawableIndexCounts(m)[i];j+=3){
            int a=idx[j],b=idx[j+1],c=idx[j+2];
            if(max({a,b,c})>=n)continue;
            auto A=point(a),B=point(b),C=point(c);
            float bx=B.X-A.X,by=B.Y-A.Y,cx=C.X-A.X,cy=C.Y-A.Y,det=bx*cy-by*cx;
            if(!isfinite(det)||fabs(det)<1e-5f)continue;
            int l=clamp(min({A.X,B.X,C.X}),0.f,scalar(out.w)),r=clamp(max({A.X,B.X,C.X})+1,0.f,scalar(out.w));
            int t=clamp(min({A.Y,B.Y,C.Y}),0.f,scalar(out.h)),d=clamp(max({A.Y,B.Y,C.Y})+1,0.f,scalar(out.h));
            for(int y=t;y<d;y++)for(int x=l;x<r;x++){
                float dx=x+.5f-A.X,dy=y+.5f-A.Y,v=(dx*cy-dy*cx)/det,w=(dy*bx-dx*by)/det,u=1-v-w;
                if(u<0||v<0||w<0)continue;
                float s=uv[a].X*u+uv[b].X*v+uv[c].X*w,h=uv[a].Y*u+uv[b].Y*v+uv[c].Y*w;
                if(!(s>=0&&s<=1&&h>=0&&h<=1))continue;
                auto src=tex.pixels+min(int((1-h)*scalar(tex.h)),tex.h-1)*tex.stride+4*min(int(s*scalar(tex.w)),tex.w-1);
                int k=y*out.w+x;
                if(stencil){mask[k]=max(mask[k],(unsigned char)(scalar(src[3])*alpha));continue;}
                float z=alpha*(clipped?((flags&csmIsInvertedMask)?255-scalar(mask[k]):scalar(mask[k]))/255.f:1.f);
                float keep=1-scalar(src[3])*z/255.f;
                auto dst=out.pixels+y*out.stride+x*4;
                for(int q=0;q<4;q++){
                    float val=scalar(dst[q])*keep+scalar(src[q])*z;
                    if(q<3&&(flags&csmBlendAdditive))val=scalar(dst[q])+scalar(src[q])*z;
                    if(q<3&&(flags&csmBlendMultiplicative))val=scalar(dst[q])*(keep+scalar(src[q])*z/255.f);
                    dst[q]=(unsigned char)clamp(val+.5f,0.f,255.f);
                }
            }
        }
    }
    void draw(Image out){
        csmUpdateModel(m);
        auto rank=csmGetRenderOrders(m);
        sort(order.begin(),order.end(),[&](int a,int b){return rank[a]<rank[b];});
        if(!scale){
            float l=1e9f,t=l,r=-l,b=-t;
            for(int i:order)if(csmGetDrawableOpacities(m)[i]>.01f){
                auto p=csmGetDrawableVertexPositions(m)[i];
                for(int j=0;j<csmGetDrawableVertexCounts(m)[i];j++){
                    l=min(l,p[j].X);r=max(r,p[j].X);t=min(t,p[j].Y);b=max(b,p[j].Y);
                }
            }
            if(!(r>l&&b>t))return;
            scale=.96f*min(scalar(out.w)/(r-l),scalar(out.h)/(b-t));x0=(l+r)/2;y0=(b+t)/2;
        }
        memset(out.pixels,0,out.stride*out.h);
        for(int i:order)if(csmGetDrawableDynamicFlags(m)[i]&csmIsVisible){
            int count=csmGetDrawableMaskCounts(m)[i];
            if(count>0){
                mask.assign(out.w*out.h,0);
                for(int j=0;j<count;j++)mesh(csmGetDrawableMasks(m)[i][j],out,true,false);
            }
            mesh(i,out,false,count>0);
        }
    }
};
#define API(name) Java_cn_fuxi_input_fuxi_PetRenderer_##name
extern "C" JNIEXPORT jlong JNICALL API(openModel)(JNIEnv* e,jobject,jbyteArray data,jobjectArray images){
    Pet* p=new Pet;
    if(p->load(e,data,images))return (jlong)p;
    delete p;return 0;
}
extern "C" JNIEXPORT jobjectArray JNICALL API(parameters)(JNIEnv* e,jobject,jlong ptr){
    auto m=((Pet*)ptr)->m;
    int n=csmGetParameterCount(m);
    auto a=e->NewObjectArray(n,e->FindClass("java/lang/String"),nullptr);
    for(int i=0;i<n;i++){auto s=e->NewStringUTF(csmGetParameterIds(m)[i]);e->SetObjectArrayElement(a,i,s);e->DeleteLocalRef(s);}
    return a;
}
extern "C" JNIEXPORT void JNICALL API(frame)(JNIEnv* e,jobject,jlong ptr,jfloatArray values,jobject bitmap){
    auto p=(Pet*)ptr;auto m=p->m;
    int n=csmGetParameterCount(m);
    if(e->GetArrayLength(values)!=n)return;
    float *v=csmGetParameterValues(m);
    e->GetFloatArrayRegion(values,0,n,v);
    for(int i=0;i<n;i++)v[i]=isfinite(v[i])?clamp(v[i],csmGetParameterMinimumValues(m)[i],csmGetParameterMaximumValues(m)[i]):csmGetParameterDefaultValues(m)[i];
    AndroidBitmapInfo info{};void *px=nullptr;
    if(!AndroidBitmap_getInfo(e,bitmap,&info)&&!AndroidBitmap_lockPixels(e,bitmap,&px)){
        p->draw({int(info.width),int(info.height),int(info.stride),(unsigned char*)px});
        AndroidBitmap_unlockPixels(e,bitmap);
    }
}
extern "C" JNIEXPORT void JNICALL API(closeModel)(JNIEnv*,jobject,jlong ptr){delete (Pet*)ptr;}
