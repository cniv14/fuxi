// g++ -std=c++17 -O2 -march=native -pthread projection_bench.cpp -o bench
// Run: bench /path/to/100m.fxlm
#define FXL_DESKTOP
#define FXL_BENCH
#include "../../app/src/main/cpp/fuxi/lang.cpp"
#include <iostream>
#include <fstream>

int main(int argc,char** argv){
    if(argc<2 || argc>3)return 1;
    bool comparePacked=argc==3 && std::string(argv[2])=="--packed";
    std::ifstream file(argv[1],std::ios::binary|std::ios::ate);
    if(!file)return 1;
    std::vector<uint8_t> bytes(file.tellg());
    file.seekg(0);
    if(!file.read((char*)bytes.data(),bytes.size()))return 1;
    auto m=std::make_unique<Decoder>(bytes.data(),bytes.size(),true);
    if(!m->mapped || m->D<576 || m->window<128)return 1;
    int ids[128];
    for(int i=0;i<128;i++)ids[i]=4+i;
    std::vector<float> z[2];
    for(auto& row:z)row.resize(m->vocab);
    using Clock=std::chrono::steady_clock;
    for(int n:{1,6,8,19,128,-1}){
        if(comparePacked && n>0 && n<8)continue;
        std::vector<double> times[2];
        for(int i=0;i<(n==128?3:9);++i){
            for(int a=0;a<2;++a){
                int mode=a^(i%2);
                m->serial=!comparePacked && mode==0;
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
        std::cout<<"tokens "<<n<<(comparePacked?" parallel/packed median ms":" serial/parallel median ms");
        for(auto& v:times){
            std::sort(v.begin(),v.end());
            std::cout<<" "<<v[v.size()/2];
        }
        std::cout<<" logits identical"<<std::endl;
    }
}
