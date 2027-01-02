// g++ -std=c++17 -O2 -march=native -ffp-contract=off -pthread projection_bench.cpp -o bench
// Run: bench /path/to/100m.fxlm --tiles (disable contraction for bitwise comparisons)
#define FXL_DESKTOP
#define FXL_BENCH
#include "../../app/src/main/cpp/fuxi/lang.cpp"
#include <iostream>
#include <fstream>

int main(int argc,char** argv){
    if(argc<2 || argc>3)return 1;
    bool comparePacked=argc==3 && std::string(argv[2])=="--packed";
    bool compareTail=argc==3 && std::string(argv[2])=="--short";
    bool siblings=argc==3 && std::string(argv[2])=="--siblings";
    bool tiles=argc==3 && std::string(argv[2])=="--tiles";
    bool fold=argc==3 && std::string(argv[2])=="--fold";
    bool single=argc==3 && std::string(argv[2])=="--single";
    bool remainder=argc==3 && std::string(argv[2])=="--remainder";
    if(argc==3 && !remainder && !single && !fold && !tiles && !comparePacked && !compareTail && !siblings)return 1;
    std::ifstream file(argv[1],std::ios::binary|std::ios::ate);
    if(!file)return 1;
    std::vector<uint8_t> bytes(file.tellg());
    file.seekg(0);
    if(!file.read((char*)bytes.data(),bytes.size()))return 1;
    auto m=std::make_unique<Decoder>(bytes.data(),bytes.size(),true);
    if(!m->mapped || m->D<576 || m->window<128)return 1;
    int ids[144];
    for(int i=0;i<144;i++)ids[i]=4+i;
    std::vector<float> z[2];
    for(auto& row:z)row.resize(m->vocab);
    using Clock=std::chrono::steady_clock;
    if(siblings){
        auto handle=reinterpret_cast<intptr_t>(m.get());
        fxlang::Tokens prefix{4,5,6,7,8};
        fxlang::prefill(handle,{prefix});
        for(int count:{2,3}){
            std::vector<fxlang::Tokens> paths(count,prefix);
            for(int i=0;i<count;++i)paths[i].push_back(9+i);
            std::vector<double> times[2];
            std::vector<float> scores[2];
            for(int round=0;round<15;++round){
                for(int a=0;a<2;++a){
                    int mode=a^(round%2);
                    m->oldTail=mode==0;
                    m->branches.clear(); // Keep the parent KV, drop all branch scores.
                    scores[mode].clear();
                    auto start=Clock::now();
                    fxlang::prefill(handle,paths);
                    times[mode].push_back(std::chrono::duration<double,std::milli>(Clock::now()-start).count());
                    for(auto& path:paths){
                        if(!m->branches.count(fxlang::windowIds(*m,path)))return 5;
                        bool hit=false; // First consumption of a pending row is a miss.
                        auto& dist=fxlang::distribution(handle,path,hit);
                        if(hit || dist.size()!=size_t(m->vocab))return 4;
                        scores[mode].insert(scores[mode].end(),dist.begin(),dist.end());
                    }
                }
                if(memcmp(scores[0].data(),scores[1].data(),scores[0].size()*sizeof(float)))return 2;
            }
            std::cout<<"siblings "<<count<<" previous/short median ms";
            for(auto& v:times){
                std::sort(v.begin(),v.end());
                std::cout<<" "<<v[v.size()/2];
            }
            std::cout<<" distributions identical"<<std::endl;
        }
        return 0;
    }
    if(single){
        std::vector<double> timings[2];
        m->eval(ids,64,z[0].data());
        for(int round=0;round<41;round++){
            ids[64]=4+round;
            for(int a=0;a<2;++a){
                int mode=a^(round%2);
                m->oldSingle=mode==0;
                auto start=Clock::now();
                m->eval(ids,65,z[mode].data());
                timings[mode].push_back(std::chrono::duration<double,std::milli>(Clock::now()-start).count());
            }
            if(memcmp(z[0].data(),z[1].data(),z[0].size()*sizeof(float)))return 2;
        }
        for(auto& v:timings){
            std::sort(v.begin(),v.end());
            std::cout<<"median "<<v[20]<<" p95 "<<v[38]<<" ms"<<std::endl;
        }
        std::cout<<"41 incremental logits identical"<<std::endl;
        return 0;
    }
    if((fold || remainder) && m->window<136)return 1;
    for(int n:remainder?std::vector<int>{2,3,4,5,6,7,9,19,33,129}:fold?std::vector<int>{33,40,65,129,136}:std::vector<int>{1,2,3,4,5,6,7,8,19,32,64,128,-1}){
        if(tiles && n<8)continue;
        if(!tiles && (n==32 || n==64))continue;
        if(compareTail && (n==128 || n<0))continue;
        if(comparePacked && n>0 && n<8)continue;
        std::vector<double> times[2];
        for(int i=0;i<(n>=128?3:fold?5:9);++i){
            for(int a=0;a<2;++a){
                int mode=a^(i%2);
                m->oldRows=tiles && mode==0;
                m->fixedBatch=fold && mode==0;
                m->oldRemainder=remainder && mode==0;
                m->serial=!remainder && !fold && !tiles && !comparePacked && !compareTail && mode==0;
                m->oldTail=compareTail && mode==0;
                m->legacy=comparePacked && mode==0;
                if(n>0)m->cached=0;
                else if(m->cached<127)return 3;
                auto start=Clock::now();
                m->eval(ids,n>0?n:128,z[mode].data());
                times[mode].push_back(std::chrono::duration<double,std::milli>(Clock::now()-start).count());
            }
            if(memcmp(z[0].data(),z[1].data(),z[0].size()*sizeof(float))){
                std::cerr<<"logit mismatch "<<n<<std::endl;return 2;
            }
        }
        std::cout<<"tokens "<<n<<(remainder?" previous/fused median ms":fold?" fixed/folded median ms":tiles?" previous/tiled median ms":compareTail?" previous/short median ms":comparePacked?" parallel/packed median ms":" serial/parallel median ms");
        for(auto& v:times){
            std::sort(v.begin(),v.end());
            std::cout<<" "<<v[v.size()/2];
        }
        std::cout<<" logits identical"<<std::endl;
    }
}
