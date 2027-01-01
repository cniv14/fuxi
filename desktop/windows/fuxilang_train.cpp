// g++ -std=c++17 -O3 -static -municode -mwindows fuxilang_train.cpp -lcomdlg32 -o FuxiLang-Train.exe
#define NOMINMAX
#define FXL_DESKTOP
#include <windows.h>
#include <commdlg.h>
#include <shellapi.h>
#include <filesystem>
#include <fstream>
#include <string>
#include <thread>
#include "../../app/src/main/cpp/fuxi/lang.cpp"
namespace fs=std::filesystem;
static std::wstring choose(const wchar_t* title,const wchar_t* filter){
    wchar_t path[32768]{};
    OPENFILENAMEW dialog{};
    dialog.lStructSize=sizeof(dialog);dialog.lpstrTitle=title;
    dialog.lpstrFilter=filter;dialog.lpstrFile=path;dialog.nMaxFile=32768;
    dialog.Flags=OFN_FILEMUSTEXIST|OFN_NOCHANGEDIR|OFN_PATHMUSTEXIST;
    return GetOpenFileNameW(&dialog)?path:L"";
}
static std::vector<uint8_t> readLocal(const fs::path& path,size_t cap){
    auto size=fs::file_size(path);
    if(!size||size>cap)throw std::runtime_error("size");
    std::vector<uint8_t> data(size);
    if(!std::ifstream(path,std::ios::binary).read((char*)data.data(),size))throw std::runtime_error("read");
    return data;
}
int WINAPI wWinMain(HINSTANCE,HINSTANCE,PWSTR,int){
    int argc=0;auto argv=CommandLineToArgvW(GetCommandLineW(),&argc);
    if(!argv)return 1;
    bool cli=argc==4;
    try {
        fs::path base=cli?argv[1]:choose(L"选择 FuxiLang 基础模型",L"FuxiLang\0*.fxlm\0");
        if(base.empty())return 0;
        fs::path sample=cli?argv[2]:choose(L"选择 UTF-8 纯文本，每行一句。内容仅在本机处理",L"文本\0*.txt\0");
        if(sample.empty())return 0;
        fs::path out=cli?fs::path(argv[3]):base.parent_path()/(base.stem().wstring()+L"-personal-"+std::to_wstring(GetTickCount64())+L".fxlm");
        if(!cli && MessageBoxW(nullptr,(L"用所选文本微调输出层，最多 8192 次更新。个人模型可能记住文本，请勿公开。原模型不变。\n\n保存到 "+out.wstring()).c_str(),L"FuxiLang 本机训练",MB_OKCANCEL)!=IDOK)return 0;
        auto data=readLocal(base,100*1024*1024);
        auto txt=readLocal(sample,16*1024*1024);
        int count=MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,(char*)txt.data(),(int)txt.size(),nullptr,0);
        if(!count)throw std::runtime_error("UTF-8");
        std::wstring lines(count,L' ');
        MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,(char*)txt.data(),(int)txt.size(),lines.data(),count);
        std::vector<uint16_t> input(lines.begin()+(lines[0]==0xfeff),lines.end());
        auto model=std::make_unique<Decoder>(data.data(),data.size());
        int steps=model->adapt(data.data(),input.data(),input.size(),8192);
        if(steps<8)throw std::runtime_error("samples");
        auto f=CreateFileW(out.c_str(),GENERIC_WRITE,0,nullptr,CREATE_NEW,FILE_ATTRIBUTE_NORMAL,nullptr);
        if(f==INVALID_HANDLE_VALUE)throw std::runtime_error("create");
        DWORD written=0;
        bool ok=WriteFile(f,data.data(),(DWORD)data.size(),&written,nullptr)&&written==data.size()&&FlushFileBuffers(f);
        CloseHandle(f);
        if(!ok){DeleteFileW(out.c_str());throw std::runtime_error("write");}
        if(!cli)MessageBoxW(nullptr,(L"训练完成，可在伏羲中导入\n"+out.wstring()).c_str(),L"FuxiLang",MB_OK);
        return 0;
    }catch(...){
        if(!cli)MessageBoxW(nullptr,L"训练失败。请检查模型、输出目录和文本。需要 UTF-8 文本（最多 16 MiB），至少 8 个可学习位置。",L"FuxiLang",MB_ICONERROR);
        return 1;
    }
}
