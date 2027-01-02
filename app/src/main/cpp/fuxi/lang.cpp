// FXL1 character decoder. Eval uses raw logits, never a chat template.
#ifndef FXL_DESKTOP
#include <jni.h>
#endif
#include <map>
#include <limits>
#include "fxscore.h"
#include <vector>
#include <array>
#include <cmath>
#include <algorithm>
#include <cstring>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <thread>
#include <system_error>
#include <condition_variable>
#include <mutex>
#ifdef __aarch64__
#include <arm_neon.h>
#endif
namespace {
constexpr int D=192,T=144,L=10,MaxDim=768;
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
// FXI8 stores weights in 192-element blocks. Activations are quantized per
// block only for linear projections. Attention and normalization stay FP32.
struct QBlock {
    float scale;
    int8_t values[D];
    void pack(const float* x){
        float high=0;
        for(int i=0;i<D;i++)high=std::max(high,std::abs(x[i]));
        scale=high/127.f;
        const float inverse=scale>1e-20f?1.f/scale:0;
        for(int i=0;i<D;i++)values[i]=int8_t(std::clamp(std::nearbyint(x[i]*inverse),-127.f,127.f));
    }
    float product(const QBlock& rhs) const{
#ifdef __aarch64__
        int32x4_t acc=vdupq_n_s32(0);
        for(int j=0;j<D;j+=16){
            auto a=vld1q_s8(values+j),b=vld1q_s8(rhs.values+j);
#if defined(__ARM_FEATURE_DOTPROD)
            acc=vdotq_s32(acc,a,b);
#else
            acc=vpadalq_s16(acc,vmull_s8(vget_low_s8(a),vget_low_s8(b)));
            acc=vpadalq_s16(acc,vmull_high_s8(a,b));
#endif
        }
        int sum=vaddvq_s32(acc);
#else
        int sum=0;
        for(int i=0;i<D;i++)sum+=int(values[i])*int(rhs.values[i]);
#endif
        return float(sum)*scale*rhs.scale;
    }
};
static_assert(sizeof(QBlock)==D+4);


struct SearchInterrupted {};
// OfflineLM serializes calls. Helpers own disjoint output rows and sleep
// between projections. Never return borrowed tensors before the last worker.
class ProjectionPool {
    std::mutex lock;
    std::condition_variable wake,done;
    std::thread threads[2];
    unsigned count=0,active=0;
    uint64_t epoch=0;
    bool quit=false;
    void* task=nullptr;
    void (*invoke)(void*)=nullptr;
    void worker(){
        uint64_t seen=0;
        std::unique_lock<std::mutex> guard(lock);
        for(;;){
            wake.wait(guard,[&]{return quit || epoch!=seen;});
            if(quit)return;
            seen=epoch;
            guard.unlock();
            invoke(task);
            guard.lock();
            if(!--active)done.notify_one();
        }
    }
public:
    ProjectionPool(){
        auto cores=std::thread::hardware_concurrency();
        try{
            while(count<2 && count+1<cores){
                threads[count]=std::thread([this]{worker();});
                ++count;
            }
        }catch(const std::system_error&){ /* retain available workers */ }
    }
    ~ProjectionPool(){
        {std::lock_guard<std::mutex> guard(lock);quit=true;}
        wake.notify_all();
        for(unsigned i=0;i<count;i++)threads[i].join();
    }
    template<class Job> void run(Job& job){
        if(!count){job();return;}
        std::unique_lock<std::mutex> guard(lock);
        task=&job;
        invoke=[](void* p){(*static_cast<Job*>(p))();};
        active=count;
        ++epoch;
        guard.unlock();
        wake.notify_all();
        job();
        guard.lock();
        done.wait(guard,[&]{return !active;});
        task=nullptr;
    }
};

// Magnitude bits of IEEE binary32 are ordered. NaNs and infinities are
// above the finite limit as well. Bound each scan to reject corrupt files early.
static bool validMappedWeights(const float* data,size_t count){
    static_assert(sizeof(float)==4 && std::numeric_limits<float>::is_iec559);
    constexpr uint32_t limit=0x43000000u; // 128.0f
    for(size_t base=0;base<count;base+=16384){
        const auto end=std::min(count,base+16384);
        size_t i=base;
#ifdef __aarch64__
        uint32x4_t peak=vdupq_n_u32(0);
        for(;i+4<=end;i+=4){
            auto bits=vreinterpretq_u32_f32(vabsq_f32(vld1q_f32(data+i)));
            peak=vmaxq_u32(peak,bits);
        }
        if(vmaxvq_u32(peak)>limit)return false;
#endif
        uint32_t high=0;
        for(;i<end;++i){
            uint32_t bits;
            std::memcpy(&bits,data+i,4);
            high=std::max(high,bits&0x7fffffffu);
        }
        if(high>limit)return false;
    }
    return true;
}

struct Decoder {
    mutable std::unique_ptr<ProjectionPool> pool;
    mutable std::vector<float> packedInputs;

#ifdef __aarch64__
    // Short suffixes and sibling branches: load each weight vector once,
    // keeping the same two FMA accumulators per position as dot().
    template<int N>
    static void projectShort(const float* const* x,const float* row,int width,
                             float* const* out,int j){
        float32x4_t lo[N]{},hi[N]{};
        for(int k=0;k<width;k+=8){
            auto a=vld1q_f32(row+k),b=vld1q_f32(row+k+4);
#pragma clang loop unroll(full)
            for(int t=0;t<N;t++){
                lo[t]=vfmaq_f32(lo[t],vld1q_f32(x[t]+k),a);
                hi[t]=vfmaq_f32(hi[t],vld1q_f32(x[t]+k+4),b);
            }
        }
        for(int t=0;t<N;t++)out[t][j]=vaddvq_f32(vaddq_f32(lo[t],hi[t]));
    }
#endif

    // Single-token decode: stream four output rows while the input vector
    // is resident in registers. Preserve the existing FP32 reduction order.
    static void projectOne(const float* x,const float* w,int width,float* out){
#ifdef __aarch64__
        float32x4_t lo[4]{},hi[4]{};
        for(int k=0;k<width;k+=8){
            auto a=vld1q_f32(x+k),b=vld1q_f32(x+k+4);
#pragma clang loop unroll(full)
            for(int r=0;r<4;r++){
                auto p=w+k+r*width;
                lo[r]=vfmaq_f32(lo[r],a,vld1q_f32(p));
                hi[r]=vfmaq_f32(hi[r],b,vld1q_f32(p+4));
            }
        }
        for(int r=0;r<4;r++)out[r]=vaddvq_f32(vaddq_f32(lo[r],hi[r]));
#else
        float a=0,b=0,c=0,d=0;
        for(int k=0;k<width;k++){
            const float v=x[k];
            a+=v*w[k];b+=v*w[k+width];c+=v*w[k+2*width];d+=v*w[k+3*width];
        }
        out[0]=a;out[1]=b;out[2]=c;out[3]=d;
#endif
    }
    // Four output rows per tile. Share the input reads across independent
    // dot products without changing the accumulation order of any output.
#ifdef __aarch64__
    template<int N> static void projectPair(const float* const* x,const float* row,int width,
                            float* const* out,int j){
        // Two rows x up to four tokens keep at most 16 accumulators live. Use the
        // original contiguous inputs; no transposed scratch on this path.
        for(int r=0;r<4;r+=2){
            float32x4_t lo[2][N]{},hi[2][N]{};
            for(int k=0;k<width;k+=8){
                const float* w=row+r*width+k;
                auto a=vld1q_f32(w),b=vld1q_f32(w+4);
                auto c=vld1q_f32(w+width),d=vld1q_f32(w+width+4);
#pragma clang loop unroll(full)
                for(int u=0;u<N;u++){
                    auto l=vld1q_f32(x[u]+k),h=vld1q_f32(x[u]+k+4);
                    lo[0][u]=vfmaq_f32(lo[0][u],l,a);
                    hi[0][u]=vfmaq_f32(hi[0][u],h,b);
                    lo[1][u]=vfmaq_f32(lo[1][u],l,c);
                    hi[1][u]=vfmaq_f32(hi[1][u],h,d);
                }
            }
            for(int v=0;v<2;v++)for(int u=0;u<N;u++)
                out[u][j+r+v]=vaddvq_f32(vaddq_f32(lo[v][u],hi[v][u]));
        }
    }
    static void projectTile(const float* const* x,const float* row,int width,
                            float* const* out,int j){
        projectPair<4>(x,row,width,out,j);
        projectPair<4>(x+4,row,width,out+4,j);
    }
    static void projectRemainder(const float* const* x,const float* row,int width,
                                 float* const* out,int j,int count){
        if(count>4){
            projectPair<3>(x,row,width,out,j);
            count-=3;x+=3;out+=3;
        }
        switch(count){
            case 2:projectPair<2>(x,row,width,out,j);break;
            case 3:projectPair<3>(x,row,width,out,j);break;
            case 4:projectPair<4>(x,row,width,out,j);break;
        }
    }
#else
    static void projectTile(const float* x,const float* row,int width,
                            float* const* out,int j,int valid=8){
        float a[8]{},b[8]{},c[8]{},d[8]{};
        for(int k=0;k<width;++k){
            for(int i=0;i<8;++i){
                float v=x[8*k+i];
                a[i]+=v*row[k];
                b[i]+=v*row[width+k];
                c[i]+=v*row[2*width+k];
                d[i]+=v*row[3*width+k];
            }
        }
        for(int i=0;i<valid;++i){
            out[i][j]=a[i];out[i][j+1]=b[i];
            out[i][j+2]=c[i];out[i][j+3]=d[i];
        }
    }
#endif
    // Interleave eight token vectors. One weight feeds all eight positions.
    // Preserve dot()'s eight independent lanes on ARM, including final reduction.
    static void projectEight(const float* packed,const float* row,int width,
                             float* const* out,int j){
#ifdef __aarch64__
        float32x4_t lo[8]{},hi[8]{};
        for(int k=0;k<width;k+=8){
#pragma clang loop unroll(full)
            for(int r=0;r<8;++r){
                auto x=packed+(k+r)*8;
                lo[r]=vfmaq_n_f32(lo[r],vld1q_f32(x),row[k+r]);
                hi[r]=vfmaq_n_f32(hi[r],vld1q_f32(x+4),row[k+r]);
            }
        }
        for(int r=0;r<4;++r){
            lo[r]=vaddq_f32(lo[r],lo[r+4]);
            hi[r]=vaddq_f32(hi[r],hi[r+4]);
        }
        auto reduce=[](const float32x4_t* v){
            return vaddq_f32(vaddq_f32(v[0],v[1]),vaddq_f32(v[2],v[3]));
        };
        float values[8];
        vst1q_f32(values,reduce(lo));
        vst1q_f32(values+4,reduce(hi));
#else
        float values[8]{};
        for(int k=0;k<width;++k)
            for(int b=0;b<8;++b)values[b]+=packed[k*8+b]*row[k];
#endif
        for(int b=0;b<8;++b)out[b][j]=values[b];
    }
#ifdef FXL_BENCH
    bool serial=false, legacy=false, oldTail=false, oldRows=false, fixedBatch=false, oldSingle=false, oldRemainder=false;
#endif
    // Access to this decoder is serialized by OfflineLM. This pointer is
    // scoped to a guided prefill; other inference never inherits its budget.
    const fxlang::SearchControl* control=nullptr;
    void checkpoint(int row)const{
        if(control && !(row%128) && control->stop())throw SearchInterrupted{};
    }
    int vocab,window,layers,headOffset;
    const int D;
    const float* mapped=nullptr;
    static constexpr int MaxBatch=40;
    std::vector<float> scratch;
#ifndef FXL_DESKTOP
    jobject owner=nullptr;
#endif
    int widths[L]{};
    std::array<int,65536> tokenId;
    struct Branch { uint64_t used=0; bool pending=false; float k[L][MaxDim],v[L][MaxDim];std::vector<float> probs,raw; };
    std::map<fxlang::Tokens,Branch> branches;
    static constexpr size_t BranchLimit=96;
    uint64_t clockTick=0;
    // New rows are provisional until projection finishes. Delaying eviction
    // means a cancelled round can discard just its own incomplete entries.
    void trimBranches(){
        while(branches.size()>BranchLimit){
            auto oldest=std::min_element(branches.begin(),branches.end(),
                [](const auto& a,const auto& b){return a.second.used<b.second.used;});
            branches.erase(oldest);
        }
    }
    int restoreParent(const fxlang::Tokens& ids){
        int keep=0,limit=int(ids.size())-1;
        while(keep<cached && keep<limit && prev[keep]==ids[keep])++keep;
        // Each saved KV row belongs to the entire prefix, including BOS.
        for(;keep<limit;++keep){
            auto saved=branches.find(fxlang::Tokens(ids.begin(),ids.begin()+keep+1));
            if(saved==branches.end())break;
            saved->second.used=++clockTick;
            for(int l=0;l<layers;l++){
                std::memcpy(k[l][keep],saved->second.k[l],D*sizeof(float));
                std::memcpy(v[l][keep],saved->second.v[l],D*sizeof(float));
            }
            prev[keep]=ids[keep];
        }
        return cached=keep;
    }
    float hidden[MaxDim];
    std::vector<float> w;
    std::vector<QBlock> quant;
    std::map<std::string,fxlang::Tokens> edges;
    int prev[T]{},cached=0;
    float k[L][T][MaxDim],v[L][T][MaxDim];
    Decoder(const uint8_t* data,size_t len,bool borrow=false)
         :D(len<4?192:!memcmp(data,"FXE1",4)?384:!memcmp(data,"FXF1",4)?576:
            (!memcmp(data,"FXD1",4)||!memcmp(data,"FXG1",4))?768:192){
        int header[5]; if(len<20)throw std::runtime_error("header");
        memcpy(header,data,20);vocab=header[1];window=header[3];
        const bool packed=data[3]=='8';
        const char kind=char(data[2]);
        if(data[0]!='F' || data[1]!='X' || (data[3]!='1' && !packed) ||
           (kind=='I' && !packed) || (kind=='L' && packed))throw std::runtime_error("magic");
        int ratio;
        switch(kind){
            case 'L':case 'I': layers=6;ratio=3;break;
            case 'W':layers=6;ratio=5;break;
            case 'A':layers=8;ratio=6;break;
            case 'B':layers=10;ratio=7;break;
            case 'C':layers=10;ratio=8;break;
            case 'D':case 'E':case 'F':case 'G':
                if(packed)throw std::runtime_error("precision");
                layers=10;ratio=kind=='D'?5:kind=='G'?3:4;break;
            default:throw std::runtime_error("architecture");
        }
        if(vocab<64||vocab>16384||header[2]!=D||(window!=32 && window!=T)||header[4]!=layers)throw std::runtime_error("format");
        headOffset=(vocab+window)*D+2*D;
        for(int l=0;l<layers;l++){
            widths[l]=(ratio+(kind=='C' && l%2)+(kind=='D' && l>=3)+
                       (kind=='E' && l>0)+(kind=='F' && l%2)+(kind=='G' && l>=4))*D;
            headOffset+=4*D*D+2*widths[l]*D+4*D;
        }
        size_t count=headOffset+vocab*D;
        if(len!=20+vocab*2+(packed?count/D*sizeof(QBlock):count*4))throw std::runtime_error("size");
        tokenId.fill(3);
        for(int i=4;i<vocab;++i){
            uint16_t c;memcpy(&c,data+20+2*i,2);tokenId[c]=i;
        }
        if(packed){
            quant.resize(count/D);
            memcpy(quant.data(),data+20+vocab*2,quant.size()*sizeof(QBlock));
            for(auto& block:quant)if(!std::isfinite(block.scale)||block.scale<0||block.scale>1.01f)
                throw std::runtime_error("invalid quantized weight");
        }else if(borrow && D>192 && (20+vocab*2)%alignof(float)==0){
            // The JNI handle holds the read-only mapping alive until closeNative.
            scratch.resize(MaxBatch*D*8);
            mapped=reinterpret_cast<const float*>(data+20+vocab*2);
            if(!validMappedWeights(mapped,count))
                throw std::runtime_error("weights");
        }else{
            w.resize(count);memcpy(w.data(),data+20+vocab*2,count*4);
            for(float x:w)if(!std::isfinite(x)||std::abs(x)>128)throw std::runtime_error("weights");
        }
    }
    float weight(int index) const{
        if(mapped)return mapped[index];
        if(quant.empty())return w[index];
        const auto& block=quant[index/D];
        return block.values[index%D]*block.scale;
    }
    // Batch traverses each row only once for all active hypotheses.
    void project(int offset,const float* const* inputs,float* const* outputs,int batch,int width,int rows) const{
        if(quant.empty()){
#ifdef FXL_BENCH
            if(!serial)
#endif
            if(mapped && D>=576 && rows>=512){
                if(!pool)pool=std::make_unique<ProjectionPool>();
                int grouped=batch-batch%8;
#ifdef FXL_BENCH
                if(legacy)grouped=0;
#endif
                int tail=batch-grouped;
#ifdef FXL_BENCH
                if(legacy || oldTail)tail=0;
#endif
                bool single=batch==1;
#ifdef FXL_BENCH
                if(oldSingle)single=false;
#endif
                bool tiled=grouped>=8 && rows%4==0;
#ifdef FXL_BENCH
                if(oldRows)tiled=false;
#endif
                bool fuseTail=tail>0 && rows%4==0 && batch>1 && (grouped==0 || tiled);
#ifdef FXL_BENCH
                if(oldRemainder)fuseTail=false;
#endif
                int packed=grouped;
#ifdef __aarch64__
                if(tiled)packed=0;
#endif
#ifndef __aarch64__
                // Desktop SIMD uses an eight-wide vector with unused lanes.
                if(tail>=2)packed+=8;
#endif
                if(packed){
                    packedInputs.resize(packed*width);
                    for(int b=0;b<packed;b+=8)
                        for(int k=0;k<width;++k)
                            for(int t=0;t<8;++t)
                                packedInputs[b*width+8*k+t]=b+t<batch ? inputs[b+t][k] : 0.f;
                }
                std::atomic<int> next{0};
                std::atomic<bool> stopped{false};
                const int tile=width>1024 || batch>=4 ? 16 : 32;
                auto work=[&]() noexcept {
                    for(;;){
                        int first=next.fetch_add(tile,std::memory_order_relaxed);
                        if(first>=rows)return;
                        if(control && control->stop()){
                            stopped.store(true,std::memory_order_relaxed);
                            return;
                        }
                        const int end=std::min(rows,first+tile);
                        if(single){
                            int j=first;
                            for(;j+4<=end;j+=4)
                                projectOne(inputs[0],mapped+offset+j*width,width,outputs[0]+j);
                            for(;j<end;++j)outputs[0][j]=dot(inputs[0],mapped+offset+j*width,width);
                            continue;
                        }
                        if(tiled){
                            for(int b=0;b<grouped;b+=8){
#ifdef __aarch64__
                                auto x=inputs+b;
#else
                                auto x=packedInputs.data()+b*width;
#endif
                                for(int j=first;j<end;j+=4)
                                    projectTile(x,mapped+offset+j*width,width,outputs+b,j);
                            }
                            if(grouped==batch)continue;
                        }
                        // A partial tile is common for 2-3 sibling candidates
                        // and for the BOS position after a full history window.
                        if(fuseTail){
                            for(int j=first;j<end;j+=4){
                                const float* row=mapped+offset+j*width;
                                if(tail==1)projectOne(inputs[grouped],row,width,outputs[grouped]+j);
#ifdef __aarch64__
                                else projectRemainder(inputs+grouped,row,width,outputs+grouped,j,tail);
#else
                                else projectTile(packedInputs.data()+grouped*width,row,width,outputs+grouped,j,tail);
#endif
                            }
                            continue;
                        }
                        for(int j=first;j<end;++j){
                            auto row=mapped+offset+j*width;
                            for(int b=0;!tiled && b<grouped;b+=8)
                                projectEight(packedInputs.data()+b*width,row,width,outputs+b,j);
                            if(tail>=2){
#ifdef __aarch64__
                                switch(tail){
                                    case 2: projectShort<2>(inputs+grouped,row,width,outputs+grouped,j);break;
                                    case 3: projectShort<3>(inputs+grouped,row,width,outputs+grouped,j);break;
                                    case 4: projectShort<4>(inputs+grouped,row,width,outputs+grouped,j);break;
                                    case 5: projectShort<5>(inputs+grouped,row,width,outputs+grouped,j);break;
                                    case 6: projectShort<6>(inputs+grouped,row,width,outputs+grouped,j);break;
                                    case 7: projectShort<7>(inputs+grouped,row,width,outputs+grouped,j);break;
                                }
#else
                                float tmp[8]{};
                                for(int k=0;k<width;k++)
                                    for(int t=0;t<8;t++)
                                        tmp[t]+=packedInputs[grouped*width+k*8+t]*row[k];
                                for(int t=0;t<tail;t++)outputs[grouped+t][j]=tmp[t];
#endif
                            }else{
                                for(int b=grouped;b<batch;++b)outputs[b][j]=dot(inputs[b],row,width);
                            }
                        }
                    }
                };
                pool->run(work);
                if(stopped.load(std::memory_order_relaxed))throw SearchInterrupted{};
                return;
            }
            for(int j=0;j<rows;++j){
                checkpoint(j);
                auto row=(mapped?mapped:w.data())+offset+j*width;
                for(int b=0;b<batch;b++)outputs[b][j]=dot(inputs[b],row,width);
            }
        }else{
            QBlock q[3][9];
            int blocks=width/D;
            for(int b=0;b<batch;b++)for(int k=0;k<blocks;k++)q[b][k].pack(inputs[b]+k*D);
            auto row=quant.data()+offset/D;
            for(int j=0;j<rows;j++,row+=blocks){
                checkpoint(j);
                for(int b=0;b<batch;b++){
                    float sum=0;
                    for(int k=0;k<blocks;k++)sum+=row[k].product(q[b][k]);
                    outputs[b][j]=sum;
                }
            }
        }
    }

    // Read each FP32 weight row once for the entire uncached block. Keep the
    // causal attention loop ordered so no token can attend to a later token.
    void prefillRows(const int* ids,int begin,int count,float* logits,
                     Branch** siblings=nullptr,float (*states)[MaxDim]=nullptr){
        constexpr int Batch=MaxBatch;
        float* x=scratch.data();
        float* h=x+Batch*D;
        float* u=h+Batch*D;
        int offset=(vocab+window)*D;
        for(int i=0;i<count;i++){
            for(int j=0;j<D;j++)
                x[i*D+j]=mapped[ids[siblings?i:begin+i]*D+j]+mapped[(vocab+begin+(siblings?0:i))*D+j];
        }
        auto normalize=[&](){
            for(int i=0;i<count;i++){
                auto row=x+i*D;
                float mean=0,var=0;
                for(int j=0;j<D;j++)mean+=row[j];
                mean/=D;
                for(int j=0;j<D;j++)var+=(row[j]-mean)*(row[j]-mean);
                float inv=1/std::sqrt(var/D+1e-5f);
                for(int j=0;j<D;j++)h[i*D+j]=(row[j]-mean)*inv*mapped[offset+j]+mapped[offset+D+j];
            }
            offset+=2*D;
        };
        auto linear=[&](const float* src,int width,float* dst,int rows){
            const float* inputs[Batch];float* outputs[Batch];
            for(int i=0;i<count;i++){
                inputs[i]=src+i*width;
                outputs[i]=dst+i*rows;
            }
            project(offset,inputs,outputs,count,width,rows);
            offset+=width*rows;
        };
        for(int l=0;l<layers;l++){
            normalize();
            linear(h,D,u,3*D);
            for(int i=0;i<count;i++){
                // Siblings all attend to the same parent. Only their last KV
                // row differs, and must be saved before the next sibling runs.
                const int t=begin+(siblings?0:i);
                auto q=u+i*3*D;
                std::copy_n(q+D,D,k[l][t]);
                std::copy_n(q+2*D,D,v[l][t]);
                if(siblings){
                    std::copy_n(q+D,D,siblings[i]->k[l]);
                    std::copy_n(q+2*D,D,siblings[i]->v[l]);
                }
                for(int r=0;r<D;r+=32){
                    float scores[T],peak=-INFINITY,z=0;
                    for(int j=0;j<=t;j++){
                        scores[j]=dot(q+r,k[l][j]+r,32)*0.1767766953f;
                        peak=std::max(peak,scores[j]);
                    }
                    for(int j=0;j<=t;j++)z+=(scores[j]=std::exp(scores[j]-peak));
                    auto a=h+i*D+r;
                    std::fill_n(a,32,0.f);
                    for(int j=0;j<=t;j++)for(int c=0;c<32;c++)a[c]+=scores[j]/z*v[l][j][r+c];
                }
            }
            linear(h,D,u,D);
            for(int i=0;i<count*D;i++)x[i]+=u[i];
            normalize();
            linear(h,D,u,widths[l]);
            for(int i=0;i<count*widths[l];i++)u[i]=std::max(0.f,u[i]);
            linear(u,widths[l],h,D);
            for(int i=0;i<count*D;i++)x[i]+=h[i];
        }
        {
            normalize();
            std::copy_n(h+(count-1)*D,D,hidden);
            if(states)for(int i=0;i<count;i++)std::copy_n(h+i*D,D,states[i]);
            if(logits){
                const float* input=hidden;
                project(headOffset,&input,&logits,1,D,vocab);
            }
        }
    }


    bool sharedPrediction()const{return mapped && D>=576;}
    bool prediction(const int* ids,int n,float* logits,const fxlang::SearchControl* request=nullptr){
        if(request && request->stop())return false;
        if(!sharedPrediction() || ids[0]!=1){eval(ids,n,logits);return true;}
        // Preserve the unnormalized head for Kotlin's double-precision softmax.
        // Only exact BOS + full window keys are reusable, including after edits.
        fxlang::Tokens key(ids,ids+n);
        auto handle=reinterpret_cast<intptr_t>(this);
        if(!branches.count(key)){
            std::vector<fxlang::Tokens> paths{fxlang::Tokens(ids+1,ids+n)};
            if(request){
                if(!fxlang::tryPrefill(handle,paths,*request))return false;
            }else fxlang::prefill(handle,paths);
        }
        auto& node=branches.at(key);
        std::copy_n(node.raw.data(),vocab,logits);
        node.used=++clockTick;
        node.pending=false;
        return true;
    }
    void warmRoots(const int* parent,int n,const int* roots,int count,
                   const fxlang::SearchControl* request=nullptr){
        // Never force a cold parent pass for speculative continuations.
        if(!sharedPrediction() || n<1 || n>=window || parent[0]!=1 ||
           count<2 || count>3 || n>cached || !std::equal(parent,parent+n,prev))return;
        std::vector<fxlang::Tokens> paths;
        for(int i=0;i<count;++i){
            fxlang::Tokens key(parent,parent+n);
            key.push_back(roots[i]);
            if(!branches.count(key))paths.emplace_back(key.begin()+1,key.end());
        }
        if(paths.size()>=2){
            auto handle=reinterpret_cast<intptr_t>(this);
            if(request)fxlang::tryPrefill(handle,paths,*request);
            else fxlang::prefill(handle,paths);
        }
    }

    void eval(const int* ids,int n,float* logits){
        int start=0;
        while(start<cached && start<n-1 && prev[start]==ids[start])++start;
        if(mapped && n-start>1){
            // Fold a short tail (often the BOS token at 128+1) into the
            // last block rather than scanning every layer's weights again.
            bool fold=sharedPrediction();
#ifdef FXL_BENCH
            if(fixedBatch)fold=false;
#endif
            for(int at=start;at<n;){
                const int left=n-at;
                const int count=fold && left<=MaxBatch?left:std::min(32,left);
                prefillRows(ids,at,count,at+count==n?logits:nullptr);
                at+=count;
            }
            cached=n;
            memcpy(prev,ids,n*sizeof(int));
            return;
        }
        float x[MaxDim],h[MaxDim],q[MaxDim*3],a[MaxDim],u[MaxDim*6],b[MaxDim];
        int p=0;
        auto linear=[&](const float* input,int width,float* out,int rows){
            project(p,&input,&out,1,width,rows);p+=width*rows;
        };
        auto norm=[&](){
            float mean=0,var=0;
            for(int i=0;i<D;i++)mean+=x[i];mean/=D;
            for(int i=0;i<D;i++)var+=(x[i]-mean)*(x[i]-mean);
            float inv=1/std::sqrt(var/D+1e-5f);
            for(int i=0;i<D;i++)h[i]=(x[i]-mean)*inv*weight(p+i)+weight(p+i+D);
            p+=2*D;
        };
        for(int t=start;t<n;t++){
            for(int j=0;j<D;j++)x[j]=weight(ids[t]*D+j)+weight((vocab+t)*D+j);
            p=(vocab+window)*D;
            for(int l=0;l<layers;l++){
                norm();linear(h,D,q,D*3);
                memcpy(k[l][t],q+D,D*sizeof(float));memcpy(v[l][t],q+2*D,D*sizeof(float));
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
                const int ff=widths[l];
                norm();linear(h,D,u,ff);
                for(int j=0;j<ff;j++)u[j]=std::max(0.f,u[j]);
                linear(u,ff,b,D);
                for(int i=0;i<D;i++)x[i]+=b[i];
            }
        }
        norm();memcpy(hidden,h,D*sizeof(float));if(logits)linear(h,D,logits,vocab);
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
        const bool packed=!quant.empty();
        if(packed){
            w.resize(quant.size()*D);
            for(size_t i=0;i<w.size();++i)w[i]=weight(i);
            quant.clear();
        }
        auto head=w.data()+w.size()-vocab*D;
        std::vector<float> original(head,head+vocab*D);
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
                        int index=j*D+k;float base=original[index];
                        head[index]=std::clamp(head[index]+.003f*grad*hidden[k],base-.045f,base+.045f);
                    }
                }
                steps++;
            }
            input[len++]=target;
        }
        if(steps>0){
            auto dest=data+20+2*vocab;
            if(packed){
                for(int j=0;j<vocab;j++){
                    QBlock row;
                    row.pack(head+j*D);
                    memcpy(dest+((head-w.data())/D+j)*sizeof(QBlock),&row,sizeof(row));
                }
            }else memcpy(dest+4*(head-w.data()),head,vocab*D*4);
        }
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
    try{
        auto model=std::make_unique<Decoder>(p,size,true);
        if(model->mapped){
            model->owner=e->NewGlobalRef(buf);
            if(!model->owner)return 0;
        }
        return reinterpret_cast<jlong>(model.release());
    }catch(...){return 0;}
}
extern "C" JNIEXPORT void JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_resetNative(JNIEnv*,jobject,jlong handle){
    fxlang::clearSearch(handle);
}
extern "C" JNIEXPORT void JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_closeNative(JNIEnv* e,jobject,jlong handle){
    auto model=reinterpret_cast<Decoder*>(handle);
    if(model && model->owner)e->DeleteGlobalRef(model->owner);
    delete model;
}
// Independent from the code-graph ticket. The UI never dereferences a
// decoder handle or waits for the inference lock to invalidate predictions.
static std::atomic<int64_t> predictionEpoch{1};
extern "C" JNIEXPORT jlong JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_epochNative(JNIEnv*,jobject,jboolean cancel){
    if(cancel)return predictionEpoch.fetch_add(1,std::memory_order_relaxed)+1;
    return predictionEpoch.load(std::memory_order_relaxed);
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_logitsNative(JNIEnv* e,jobject,jlong handle,jintArray ids,jlong ticket){
    auto* model=reinterpret_cast<Decoder*>(handle);int n=e->GetArrayLength(ids);
    if(!model||n<1||n>model->window)return nullptr;
    int input[T];e->GetIntArrayRegion(ids,0,n,input);
    for(int i=0;i<n;i++)if(input[i]<0||input[i]>=model->vocab)return nullptr;
    auto out=e->NewFloatArray(model->vocab);if(!out)return nullptr;
    auto* z=e->GetFloatArrayElements(out,nullptr);if(!z)return nullptr;
    fxlang::SearchControl request{&predictionEpoch,ticket};
    bool valid=model->prediction(input,n,z,ticket?&request:nullptr);
    e->ReleaseFloatArrayElements(out,z,valid?0:JNI_ABORT);
    return valid?out:nullptr;
}

extern "C" JNIEXPORT void JNICALL Java_cn_fuxi_input_fuxi_OfflineLM_warmRootsNative(
        JNIEnv* e,jobject,jlong handle,jintArray parent,jintArray roots,jlong ticket){
    auto* m=reinterpret_cast<Decoder*>(handle);
    if(!m || !m->sharedPrediction())return;
    int n=e->GetArrayLength(parent),count=e->GetArrayLength(roots);
    if(n<1 || n>=m->window || count<2 || count>3)return;
    int ids[T],tokens[3];
    e->GetIntArrayRegion(parent,0,n,ids);
    e->GetIntArrayRegion(roots,0,count,tokens);
    for(int i=0;i<count;++i)if(tokens[i]<0 || tokens[i]>=m->vocab)return;
    fxlang::SearchControl request{&predictionEpoch,ticket};
    m->warmRoots(ids,n,tokens,count,&request);
}

#endif

namespace fxlang {
Tokens tokenize(intptr_t handle,const std::string& text){
    auto& model=*reinterpret_cast<Decoder*>(handle);
    Tokens tokens;
    for(size_t i=0;i<text.size();){
        unsigned c=(unsigned char)text[i++];
        int more=c<128?0:c<224?1:c<240?2:3;
        if(more)c&=0x7f>>(more+1);
        while(more-->0 && i<text.size())c=(c<<6)|(text[i++]&63);
        if(c>='A'&&c<='Z')c+=32;
        tokens.push_back(c<65536?model.tokenId[c]:3);
    }
    return tokens;
}
void clearSearch(intptr_t handle){
    auto& model=*reinterpret_cast<Decoder*>(handle);
    model.branches.clear();model.edges.clear();model.clockTick=0;
    model.cached=0;
}
Tokens edgeTokens(intptr_t handle,const std::string& text){
    auto& cache=reinterpret_cast<Decoder*>(handle)->edges;
    auto it=cache.find(text);
    if(it!=cache.end())return it->second;
    if(cache.size()>=8192)cache.clear();
    return cache.emplace(text,tokenize(handle,text)).first->second;
}
static Tokens windowIds(const Decoder& model,const Tokens& text){
    Tokens ids{1};
    ids.insert(ids.end(),text.end()-std::min<size_t>(text.size(),model.window-1),text.end());
    return ids;
}
int missingRows(intptr_t handle,const std::vector<Tokens>& prefixes){
    auto& model=*reinterpret_cast<Decoder*>(handle);
    std::vector<Tokens> missing;
    for(const auto& text:prefixes){
        auto key=windowIds(model,text);
        if(!model.branches.count(key) && std::find(missing.begin(),missing.end(),key)==missing.end())
            missing.push_back(std::move(key));
    }
    return int(missing.size());
}
void prefill(intptr_t handle,const std::vector<Tokens>& prefixes){
    auto& model=*reinterpret_cast<Decoder*>(handle);
    auto& cache=model.branches;
    const int D=model.D;
    float hidden[3][MaxDim];
    const float* inputs[3];
    float* outputs[3];
    Decoder::Branch* projected[3];
    int count=0;
    // Batch the entire transformer, not just the final projection, when
    // several legal continuations branch from a resident KV prefix.
    if(model.mapped && prefixes.size()>1 && prefixes.size()<=3){
        std::vector<Tokens> rows;
        for(const auto& text:prefixes){
            auto ids=windowIds(model,text);
            if(cache.count(ids) || std::find(rows.begin(),rows.end(),ids)!=rows.end())continue;
            rows.push_back(std::move(ids));
        }
        if(rows.size()>1 && std::all_of(rows.begin(),rows.end(),[&](const Tokens& ids){
            return ids.size()==rows.front().size() &&
                   std::equal(ids.begin(),ids.end()-1,rows.front().begin());
        }) && model.restoreParent(rows.front())==int(rows.front().size())-1){
            Decoder::Branch* nodes[3];
            int tokens[3];
            for(auto& ids:rows){
                auto& node=cache[ids];
                node.pending=true;
                node.probs.resize(model.vocab);
                nodes[count]=projected[count]=&node;
                tokens[count]=ids.back();
                inputs[count]=hidden[count];
                outputs[count++]=node.probs.data();
            }
            const int pos=int(rows.back().size())-1;
            model.prefillRows(tokens,pos,count,nullptr,nodes,hidden);
            model.cached=pos+1;
            model.prev[pos]=tokens[count-1];
        }
    }
    for(const auto& text:prefixes){
        if(count==3)break;
        auto ids=windowIds(model,text);
        if(cache.count(ids))continue;
        const int n=int(ids.size());
        model.restoreParent(ids);
        auto& node=cache[ids];auto& z=node.probs;
        z.resize(model.vocab);
        model.eval(ids.data(),n,nullptr);
        node.pending=true;
        std::copy_n(model.hidden,D,hidden[count]);
        inputs[count]=hidden[count];
        projected[count]=&node;
        outputs[count++]=z.data();
        for(int l=0;l<model.layers;l++){
            std::memcpy(node.k[l],model.k[l][n-1],D*sizeof(float));
            std::memcpy(node.v[l],model.v[l][n-1],D*sizeof(float));
        }
    }
    if(!count)return;
    const int offset=model.headOffset;
    model.project(offset,inputs,outputs,count,D,model.vocab);
    for(int i=0;i<count;i++){
        auto z=outputs[i];
        if(model.sharedPrediction())projected[i]->raw.assign(z,z+model.vocab);
        float high=*std::max_element(z,z+model.vocab),sum=0;
        for(int j=0;j<model.vocab;j++)sum+=std::exp(z[j]-high);
        float norm=high+std::log(sum);
        for(int j=0;j<model.vocab;j++)z[j]-=norm;
    }
    // Keep all requested rows, including hits in a mixed hot/cold batch.
    for(const auto& text:prefixes){
        auto it=cache.find(windowIds(model,text));
        if(it!=cache.end())it->second.used=++model.clockTick;
    }
    model.trimBranches();
}
bool tryPrefill(intptr_t handle,const std::vector<Tokens>& prefixes,const SearchControl& control){
    if(control.stop())return false;
    auto& model=*reinterpret_cast<Decoder*>(handle);
    std::vector<Tokens> fresh;
    for(const auto& t:prefixes){
        auto key=windowIds(model,t);
        if(!model.branches.count(key))fresh.push_back(std::move(key));
    }
    if(fresh.empty())return true;
    struct Scope {
        Decoder& m;
        std::vector<Tokens>& keys;
        bool done=false;
        ~Scope(){
            m.control=nullptr;
            if(done)return;
            m.cached=0;
            for(const auto& key:keys)m.branches.erase(key);
        }
    } scope{model,fresh};
    model.control=&control;
    try{
        prefill(handle,prefixes);
        scope.done=true;
        return true;
    }catch(const SearchInterrupted&){return false;}
}
const std::vector<float>& distribution(intptr_t handle,const Tokens& text,bool& hit){
    auto& model=*reinterpret_cast<Decoder*>(handle);
    auto ids=windowIds(model,text);
    if(!model.branches.count(ids))prefill(handle,{text});
    auto& node=model.branches.at(ids);
    node.used=++model.clockTick;
    hit=!node.pending;
    node.pending=false;
    return node.probs;
}
}
