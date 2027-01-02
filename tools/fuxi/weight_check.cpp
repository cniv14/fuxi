#define FXL_DESKTOP
#include "../../app/src/main/cpp/fuxi/lang.cpp"
#include <fstream>
#include <iostream>
#include <cassert>
static bool original(const float* p,size_t n){
    for(size_t i=0;i<n;i++)if(!std::isfinite(p[i])||std::abs(p[i])>128)return false;
    return true;
}
int main(int argc,char** argv){
    if(argc!=2)return 1;
    std::vector<float> test(16389);
    for(int i:{0,3,16383,16384,16388}){
        for(float f:{128.f,-128.f,0.f,-0.f,129.f,-129.f,NAN,INFINITY,-INFINITY,std::nextafter(128.f,129.f)}){
            test[i]=f;
            assert(validMappedWeights(test.data(),test.size())==original(test.data(),test.size()));
        }
        test[i]=0;
    }
    std::ifstream file(argv[1],std::ios::binary|std::ios::ate);
    if(!file)return 1;
    std::vector<uint8_t> bytes(file.tellg());
    file.seekg(0);
    if(!file.read((char*)bytes.data(),bytes.size()))return 1;
    auto m=std::make_unique<Decoder>(bytes.data(),bytes.size(),true);
    assert(m->mapped);
    size_t count=m->headOffset+m->D*m->vocab;
    using Clock=std::chrono::steady_clock;
    std::vector<double> times[2];
    for(int i=0;i<9;i++)for(int k=0;k<2;k++){
        int mode=k^(i%2);
        auto start=Clock::now();
        bool ok=(mode?validMappedWeights:original)(m->mapped,count);
        if(!ok)return 2;
        times[mode].push_back(std::chrono::duration<double,std::milli>(Clock::now()-start).count());
    }
    std::cout<<"weights "<<count<<" validation before/after ms";
    for(auto& v:times){std::sort(v.begin(),v.end());std::cout<<" "<<v[4];}
    std::cout<<std::endl;
}
