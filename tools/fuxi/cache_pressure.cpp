// g++ -std=c++17 -O2 -march=native -pthread cache_pressure.cpp -o pressure
// Pass the 100m FP32 model. Compile with -DFXL_BASELINE against beta9.14 for comparison.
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
    if(!m->sharedPrediction() || m->vocab<150)return 1;
    auto id=reinterpret_cast<intptr_t>(m.get());
    using namespace fxlang;
    using Clock=std::chrono::steady_clock;
    auto row=[](int i){return Tokens{4,5,6,7,i};};
    std::vector<double> overflow,switched;
    for(int round=0;round<5;++round){
        clearSearch(id);
        bool hit=false;
        distribution(id,{4,5,6,7},hit);
        for(int i=10;i<103;i+=3)prefill(id,{row(i),row(i+1),row(i+2)});
        prefill(id,{row(103),row(104)});
        assert(m->branches.size()==96);
        auto expected=distribution(id,row(10),hit);
        distribution(id,row(11),hit);
        auto begin=Clock::now();
        prefill(id,{row(105)});
        auto actual=distribution(id,row(10),hit);
        overflow.push_back(std::chrono::duration<double,std::milli>(Clock::now()-begin).count());
        assert(actual.size()==expected.size());
        for(size_t j=0;j<actual.size();++j)assert(std::abs(actual[j]-expected[j])<1e-4);
#ifndef FXL_BASELINE
        assert(hit && m->branches.size()==96 && missingRows(id,{row(11)})==0);
        assert(missingRows(id,{row(10),row(106),row(106)})==1);
        prefill(id,{row(10),row(106),row(107)});
        assert(missingRows(id,{row(10),row(106),row(107)})==0);
        SearchControl control;
        control.deadline=Clock::now()+std::chrono::milliseconds(1);
        assert(!tryPrefill(id,{row(110),row(111),row(112)},control));
        assert(m->branches.size()==96 && missingRows(id,{row(110),row(111),row(112)})==3);
        assert(missingRows(id,{row(10),row(106),row(107)})==0);
#endif
    }
    for(int round=0;round<11;++round){
        clearSearch(id);
        bool hit=false;
        distribution(id,row(10),hit);
        distribution(id,row(11),hit);
        std::vector<Tokens> paths(3,row(10));
        for(int i=0;i<3;++i)paths[i].push_back(12+i);
        auto begin=Clock::now();
        prefill(id,paths);
        switched.push_back(std::chrono::duration<double,std::milli>(Clock::now()-begin).count());
        for(auto& path:paths){
            auto z=distribution(id,path,hit);
            Tokens input{1};input.insert(input.end(),path.begin(),path.end());
            std::vector<float> raw(m->vocab);
            m->cached=0;
            m->eval(input.data(),int(input.size()),raw.data());
            for(int j=1;j<m->vocab;++j)assert(std::abs((raw[j]-raw[0])-(z[j]-z[0]))<1e-4);
        }
    }
    for(auto* v:{&overflow,&switched}){
        std::sort(v->begin(),v->end());
        std::cout<<(v==&overflow?"overflow + revisit":"switch + three continuations")
                 <<" median ms "<<(*v)[v->size()/2]<<std::endl;
    }
    clearSearch(id);
    assert(!m->cached && m->branches.empty());
}
