// CPU-only phrase replay helper. Sends vocabulary log probabilities to
// PhraseReplay.kt over a local pipe. No keyboard events or text logging.
#define FXL_DESKTOP
#include "../../app/src/main/cpp/fuxi/lang.cpp"
#include <iostream>
#include <fstream>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#endif
int main(int argc,char** argv){
    if(argc!=2)return 1;
    std::ifstream f(argv[1],std::ios::binary|std::ios::ate);
    if(!f)return 1;
    std::vector<uint8_t> file(f.tellg());
    f.seekg(0);
    if(!f.read((char*)file.data(),file.size()))return 1;
    auto m=std::make_unique<Decoder>(file.data(),file.size(),true);
    auto handle=reinterpret_cast<intptr_t>(m.get());
#ifdef _WIN32
    _setmode(_fileno(stdout),_O_BINARY);
#endif
    std::cout.write((char*)file.data()+4,4);
    std::cout.write((char*)file.data()+20,m->vocab*2).flush();
    std::string text;
    while(std::getline(std::cin,text)){
        if(text.empty()){fxlang::clearSearch(handle);continue;}
        auto key=fxlang::windowIds(*m,fxlang::tokenize(handle,text));
        std::vector<float> z(m->vocab);
        if(!m->prediction(key.data(),int(key.size()),z.data()))return 2;
        std::cout.write((char*)z.data(),z.size()*4).flush();
    }
}
