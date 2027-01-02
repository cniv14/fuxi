// Compile with -std=c++17 -O2 -pthread and pass the 100m FP32 file.
#define FXL_DESKTOP
#include "../../app/src/main/cpp/fuxi/lang.cpp"
#include <fstream>
#include <iostream>
#include <cassert>
int main(int argc,char** argv){
    if(argc!=2)return 1;
    std::ifstream f(argv[1],std::ios::binary|std::ios::ate);
    if(!f)return 1;
    std::vector<uint8_t> file(f.tellg());
    f.seekg(0);
    if(!f.read((char*)file.data(),file.size()))return 1;
    auto m=std::make_unique<Decoder>(file.data(),file.size(),true);
    if(!m->sharedPrediction() || m->window<129)return 1;
    using Clock=std::chrono::steady_clock;
    std::atomic<int64_t> epoch{1};
    int ids[129]={1};
    for(int i=1;i<129;i++)ids[i]=4+i%32;
    std::vector<float> root(m->vocab),z(m->vocab);
    assert(m->prediction(ids,4,root.data()));
    int roots[]{40,41,42};
    fxlang::SearchControl stale{&epoch,0};
    m->warmRoots(ids,4,roots,3,&stale);
    assert(m->branches.size()==1);
    for(int i=1;i<=8;i++){
        fxlang::SearchControl control{&epoch,i};
        Clock::time_point stopped;
        std::thread cancel([&]{
            std::this_thread::sleep_for(std::chrono::milliseconds(i+2));
            stopped=Clock::now();
            epoch.fetch_add(1);
        });
        bool ready=m->prediction(ids,129,z.data(),&control);
        auto end=Clock::now();
        cancel.join();
        assert(!ready && !m->control && m->branches.size()==1);
        assert(m->prediction(ids,4,z.data()) && z==root);
        std::cout<<"stop to return ms "<<std::chrono::duration<double,std::milli>(end-stopped).count()<<std::endl;
    }
    fxlang::SearchControl fresh{&epoch,9};
    assert(m->prediction(ids,129,z.data(),&fresh));
    fxlang::clearSearch(reinterpret_cast<intptr_t>(m.get()));
    std::vector<float> clean(m->vocab);
    m->eval(ids,129,clean.data());
    assert(clean==z);
    std::cout<<"OK: cancelled prefill, retained parent, clean retry"<<std::endl;
}
