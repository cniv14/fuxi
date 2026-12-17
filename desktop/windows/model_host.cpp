// Session-local controller. Only the disposable worker loads llama.cpp/CUDA.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <msctf.h>
#include <filesystem>
#include <fstream>
#include <string>
#include <algorithm>
#include "user_data.h"

namespace fs=std::filesystem;
namespace {
constexpr GUID service{0x7b1d0d44,0xc482,0x47c1,{0xb6,0x02,0x43,0x80,0x6e,0x1c,0x55,0x19}};
constexpr GUID profile{0xf3c3483c,0xc48c,0x47c0,{0xba,0xc1,0xb7,0xca,0x7d,0x5c,0x6f,0x05}};
constexpr auto filename=L"Qwen3-0.6B-Base-Q8_0.gguf";
struct Options {
    bool enabled=true,gpu=true;
    std::string student;
    unsigned seconds=60;
    void read(const fs::path& file) {
        std::ifstream input(file);
        if (!input) return;
        std::string line;
        while (std::getline(input,line)) {
            const auto i=line.find('=');
            if (i==std::string::npos) continue;
            if(line.substr(0,i)=="student_version"){
                auto value=line.substr(i+1);
                if(!value.empty() && value.back()=='\r')value.pop_back();
                student=value.rfind("run-",0)==0 && value.size()<=48 &&
                    value.find_first_not_of("0123456789-",4)==std::string::npos ? value : "";
                continue;
            }
            try {
                const int value=std::stoi(line.substr(i+1));
                if (line.substr(0,i)=="model_enabled") enabled=value!=0;
                if (line.substr(0,i)=="model_gpu") gpu=value!=0;
                if (line.substr(0,i)=="model_release_seconds") seconds=std::clamp(value,0,3600);
            } catch (...) {}
        }
    }
};

std::wstring quote(const fs::path& value) {return L"\""+value.wstring()+L"\"";}
bool exists_file(const fs::path& file) {
    std::error_code ec;
    return fs::is_regular_file(file,ec);
}

struct Worker {
    HANDLE process=nullptr,stop=nullptr,job=nullptr;
    ULONGLONG stopping=0;
    std::wstring event_name;
    fs::path program,folder,runtime,model,lab;
    std::wstring command;
    bool configure(const fs::path& root,const fs::path& user) {
        const bool packaged=exists_file(root/L"FuxiSettings.exe");
        auto base=packaged || !exists_file(root.parent_path()/L"models"/filename) ? root : root.parent_path();
        runtime=root/L"runtime";
        if (!packaged && !exists_file(runtime/L"llama.dll"))
            runtime=L"D:/AI/llama-b10435-bin-win-cuda-13.3-x64";
        model=base/L"models"/filename;
        lab=base/L"distill";
        if (packaged) {
            program=root/L"FuxiSettings.exe";
            command=quote(program)+L" --serve";
        } else {
            std::ifstream interpreter(root/L"windows/model-python.txt");
            std::string path;
            if (!std::getline(interpreter,path)) return false;
            program=fs::u8path(path);
            if (!program.is_absolute() || program.filename()!=L"pythonw.exe" || !exists_file(program)) return false;
            command=quote(program)+L" -X utf8 "+quote(root/L"windows/model_service.py");
        }
        folder=root;
        event_name=L"Local\\Fuxi.Release."+std::to_wstring(GetCurrentProcessId());
        stop=CreateEventW(nullptr,TRUE,FALSE,event_name.c_str());
        job=CreateJobObjectW(nullptr,nullptr);
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits{};
        limits.BasicLimitInformation.LimitFlags=JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        if (!stop || !job || !SetInformationJobObject(job,JobObjectExtendedLimitInformation,&limits,sizeof(limits)))
            return false;
        command+=L" --build "+quote(root)+L" --profile "+quote((packaged?user:base)/L"profile.sqlite3")+
            L" --stop-event "+event_name;
        return true;
    }
    void launch(const Options& options) {
        STARTUPINFOW si{sizeof(si)};
        PROCESS_INFORMATION pi{};
        ResetEvent(stop);
        auto args=command;
        args+=options.gpu ? L" --gpu-layers 99" : L" --gpu-layers 0";
        if (!options.student.empty()) {
            const auto student=lab/fs::u8path(options.student)/L"student.npz";
            if (!exists_file(student)) return;
            args+=L" --student "+quote(student);
        } else {
            auto backend=runtime;
            if (!options.gpu && exists_file(folder/L"cpu-runtime/llama.dll")) backend=folder/L"cpu-runtime";
            if (!exists_file(model) || !exists_file(backend/L"llama.dll")) return;
            args+=L" --runtime "+quote(backend)+L" --model "+quote(model);
        }
        if (!CreateProcessW(program.c_str(),args.data(),nullptr,nullptr,FALSE,CREATE_NO_WINDOW|CREATE_SUSPENDED,
                            nullptr,folder.c_str(),&si,&pi)) return;
        if (!AssignProcessToJobObject(job,pi.hProcess) || ResumeThread(pi.hThread)==DWORD(-1)) {
            TerminateProcess(pi.hProcess,1);
            CloseHandle(pi.hProcess);
        } else process=pi.hProcess;
        CloseHandle(pi.hThread);
    }
    void release(ULONGLONG now) {
        if (!process || stopping) return;
        stopping=now;
        SetEvent(stop);
    }
    void poll(ULONGLONG now) {
        if (!process) return;
        if (WaitForSingleObject(process,0)==WAIT_OBJECT_0) {
            CloseHandle(process);
            process=nullptr;
            stopping=0;
        } else if (stopping && now-stopping>=10000) {
            // Only this worker and its own bootloader are in this job.
            TerminateJobObject(job,1);
        }
    }
    ~Worker() {
        if (process) { SetEvent(stop); WaitForSingleObject(process,3000); CloseHandle(process); }
        if (job) CloseHandle(job);
        if (stop) CloseHandle(stop);
    }
};

bool selected(ITfInputProcessorProfileMgr* profiles) {
    TF_INPUTPROCESSORPROFILE active{};
    if (profiles && profiles->GetActiveProfile(GUID_TFCAT_TIP_KEYBOARD,&active)==S_OK &&
        active.clsid==service && active.guidProfile==profile) return true;
    // Per-window layouts can differ from this background thread's layout.
    const auto tid=GetWindowThreadProcessId(GetForegroundWindow(),nullptr);
    const auto marker=L"Local\\Fuxi.Active."+std::to_wstring(tid);
    HANDLE active_thread=OpenEventW(SYNCHRONIZE,FALSE,marker.c_str());
    if (!active_thread) return false;
    CloseHandle(active_thread);
    return true;
}

int run() {
    HANDLE instance=CreateMutexW(nullptr,FALSE,L"Local\\Fuxi.ModelHost.v60");
    if (!instance || GetLastError()==ERROR_ALREADY_EXISTS) return 0;
    wchar_t file[32768]{};
    if (!GetModuleFileNameW(nullptr,file,ARRAYSIZE(file))) return 1;
    const auto root=fs::path(file).parent_path();
    const auto user=fuxi_user_dir(root);
    Worker worker;
    if (!worker.configure(root,user)) return 2;
    ITfInputProcessorProfileMgr* profiles=nullptr;
    CoCreateInstance(CLSID_TF_InputProcessorProfiles,nullptr,CLSCTX_INPROC_SERVER,
                     IID_ITfInputProcessorProfileMgr,reinterpret_cast<void**>(&profiles));
    HANDLE pending=CreateEventW(nullptr,TRUE,FALSE,L"Local\\Fuxi.ModelCooling.v60");
    HANDLE quit=CreateEventW(nullptr,TRUE,FALSE,L"Local\\Fuxi.ModelQuit.v60");
    Options settings;
    ULONGLONG away=0,retry=0,refresh=0;
    bool done=false;
    while (!done) {
        MSG msg;
        while (PeekMessageW(&msg,nullptr,0,0,PM_REMOVE)) {
            if (msg.message==WM_QUIT) done=true;
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        const auto now=GetTickCount64();
        worker.poll(now);
        if (now>=refresh) {
            const auto config=user/L"ui.ini";
            Options next;
            next.read(exists_file(config)?config:root/L"ui.ini");
            if(next.student!=settings.student || next.gpu!=settings.gpu){
                worker.release(now);
                retry=away=0;
            }
            settings=next;
            refresh=now+750;
            if (!exists_file(file)) break;
        }
        if (WaitForSingleObject(quit,0)==WAIT_OBJECT_0) break;
        if (!settings.enabled){
            worker.release(now);
            retry=away=0;
            ResetEvent(pending);
        } else if (selected(profiles)) {
            away=0;
            ResetEvent(pending);
            if (!worker.process && now>=retry) {
                worker.launch(settings);
                retry=now+15000;
            }
        } else if (worker.process) {
            if (!away) away=now;
            SetEvent(pending);
            if (now-away>=settings.seconds*1000ULL) {
                worker.release(now);
                retry=0;
            }
        } else {
            ResetEvent(pending);
        }
        MsgWaitForMultipleObjectsEx(1,&quit,350,QS_ALLINPUT,MWMO_INPUTAVAILABLE);
    }
    if (profiles) profiles->Release();
    CloseHandle(pending);
    CloseHandle(quit);
    return 0;
}
}

int WINAPI wWinMain(HINSTANCE,HINSTANCE,LPWSTR,int) {
    HRESULT init=CoInitialize(nullptr);
    int result=1;
    try { result=run(); } catch (...) {}
    if (SUCCEEDED(init)) CoUninitialize();
    return result;
}
