// g++ -std=c++17 -O2 -march=native -pthread prediction_bench.cpp -o bench
// Run with a mapped 100m FP32 model. Excludes Kotlin, JNI and UI time.
#define FXL_DESKTOP
#include "../../app/src/main/cpp/fuxi/lang.cpp"
#include <fstream>
#include <iostream>
#include <cassert>

int main(int argc,char** argv){
    if(argc!=2)return 1;
    std::ifstream file(argv[1],std::ios::binary|std::ios::ate);
    if(!file)return 1;
    std::vector<uint8_t> bytes(file.tellg());
    file.seekg(0);
    if(!file.read((char*)bytes.data(),bytes.size()))return 1;
    auto m=std::make_unique<Decoder>(bytes.data(),bytes.size(),true);
    if(!m->sharedPrediction() || m->window<129)return 1;
    auto handle=reinterpret_cast<intptr_t>(m.get());
    using Clock=std::chrono::steady_clock;
    using Row=std::vector<float>;
    fxlang::Tokens parent{1,4,5,6,7,8};
    int roots[]={9,10,11};
    double worst=0;
    int checked=0;
    auto compare=[&](const Row& a,const Row& b){
        assert(a.size()==b.size());
        for(size_t i=0;i<a.size();i++){
            double delta=std::abs(double(a[i])-b[i]);
            assert(std::isfinite(delta) && delta<1e-4);
            worst=std::max(worst,delta);
        }
        for(size_t start=0;start<a.size();start+=m->vocab){
            auto top=[&](const Row& z){
                std::vector<int> order;
                for(int j=4;j<m->vocab;++j)order.push_back(j);
                std::partial_sort(order.begin(),order.begin()+8,order.end(),[&](int i,int j){
                    return z[start+i]==z[start+j]?i<j:z[start+i]>z[start+j];
                });
                order.resize(8);
                return order;
            };
            assert(top(a)==top(b));
            ++checked;
        }
    };
    for(int count:{0,2,3}){
        std::vector<double> times[2];
        Row results[2];
        for(int round=0;round<11;++round){
            for(int a=0;a<2;++a){
                int mode=a^(round%2);
                fxlang::clearSearch(handle);
                fxlang::prefill(handle,{fxlang::Tokens(parent.begin()+1,parent.end())});
                results[mode].resize(std::max(count,1)*m->vocab);
                auto start=Clock::now();
                if(mode && count)m->warmRoots(parent.data(),parent.size(),roots,count);
                if(mode)assert(m->branches.size()==size_t(1+count));
                for(int i=0;i<std::max(count,1);i++){
                    auto ids=parent;
                    if(count)ids.push_back(roots[i]);
                    float* z=results[mode].data()+i*m->vocab;
                    if(mode)m->prediction(ids.data(),ids.size(),z);
                    else m->eval(ids.data(),ids.size(),z);
                }
                times[mode].push_back(std::chrono::duration<double,std::milli>(Clock::now()-start).count());
            }
            compare(results[0],results[1]);
        }
        std::cout<<"roots "<<count<<" previous/current median ms";
        for(auto& v:times){
            std::sort(v.begin(),v.end());
            std::cout<<" "<<v[v.size()/2];
        }
        std::cout<<" raw logits checked"<<std::endl;
    }
    auto reference=std::make_unique<Decoder>(bytes.data(),bytes.size(),true);
    auto check=[&](fxlang::Tokens x){
        Row a(m->vocab),b(m->vocab);
        m->prediction(x.data(),x.size(),a.data());
        reference->eval(x.data(),x.size(),b.data());
        compare(a,b);
        assert(m->branches.size()<=96);
    };
    for(int i:{9,11,10,9}){
        auto x=parent;x.push_back(i);x.push_back(12);
        check(x);x[2]=15;check(x);check(parent);
    }
    fxlang::clearSearch(handle);
    assert(m->branches.empty() && !m->cached);
    m->warmRoots(parent.data(),parent.size(),roots,3);
    assert(m->branches.empty());
    fxlang::Tokens full(129,5);full[0]=1;full[1]=12;
    check(full);full[1]=5;full.back()=12;check(full);check(parent);
    std::cout<<"top-8 rankings checked "<<checked<<" max logit delta "<<worst<<std::endl;
    std::cout<<"OK: extension, edited prefix, truncation, field reset, cold parent and shifted 128-token window"<<std::endl;
}
