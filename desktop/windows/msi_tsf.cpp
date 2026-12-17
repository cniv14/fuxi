// Native, deferred MSI actions. MSI owns the COM server registry keys and
// files. These actions only manage the language profile and TSF categories.
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <msi.h>
#include <msiquery.h>
#include <msctf.h>
#include <cwchar>

namespace {
constexpr GUID service{0x7b1d0d44,0xc482,0x47c1,{0xb6,0x02,0x43,0x80,0x6e,0x1c,0x55,0x19}};
constexpr GUID profile{0xf3c3483c,0xc48c,0x47c0,{0xba,0xc1,0xb7,0xca,0x7d,0x5c,0x6f,0x05}};
constexpr GUID tray{0x25504fb4,0x7bab,0x4bc1,{0x9c,0x69,0xcf,0x81,0x89,0x0f,0x0e,0xf5}};
constexpr GUID immersive{0x13a016df,0x560b,0x46cd,{0x94,0x7a,0x4c,0x3a,0xf1,0xe0,0xe3,0x5d}};

UINT update(MSIHANDLE session, bool install) {
    wchar_t icon[32768]{};
    DWORD length=ARRAYSIZE(icon);
    if (install && (MsiGetPropertyW(session,L"CustomActionData",icon,&length)!=ERROR_SUCCESS || !length))
        return ERROR_INSTALL_FAILURE;
    const HRESULT init=CoInitializeEx(nullptr,COINIT_APARTMENTTHREADED);
    if (FAILED(init) && init!=RPC_E_CHANGED_MODE) return ERROR_INSTALL_FAILURE;
    ITfInputProcessorProfiles* profiles=nullptr;
    ITfCategoryMgr* categories=nullptr;
    ITfInputProcessorProfileMgr* manager=nullptr;
    HRESULT hr=CoCreateInstance(CLSID_TF_InputProcessorProfiles,nullptr,CLSCTX_INPROC_SERVER,
                                IID_ITfInputProcessorProfiles,reinterpret_cast<void**>(&profiles));
    if (SUCCEEDED(hr)) hr=CoCreateInstance(CLSID_TF_CategoryMgr,nullptr,CLSCTX_INPROC_SERVER,
                                           IID_ITfCategoryMgr,reinterpret_cast<void**>(&categories));
    const GUID groups[]={GUID_TFCAT_TIP_KEYBOARD,tray,immersive};
    if (SUCCEEDED(hr) && install) {
        hr=profiles->QueryInterface(IID_ITfInputProcessorProfileMgr,reinterpret_cast<void**>(&manager));
        if (SUCCEEDED(hr)) hr=profiles->Register(service);
        for (const auto& group : groups)
            if (SUCCEEDED(hr)) hr=categories->RegisterCategory(service,group,service);
        if (SUCCEEDED(hr)) hr=manager->RegisterProfile(service,0x804,profile,L"伏羲",2,icon,length,
                                                        0,nullptr,0,TRUE,0);
    } else if (SUCCEEDED(hr)) {
        for (const auto& group : groups) categories->UnregisterCategory(service,group,service);
        profiles->RemoveLanguageProfile(service,0x804,profile);
        hr=profiles->Unregister(service);
    }
    if (manager) manager->Release();
    if (categories) categories->Release();
    if (profiles) profiles->Release();
    if (SUCCEEDED(init)) CoUninitialize();
    if (FAILED(hr)) {
        MSIHANDLE row=MsiCreateRecord(1);
        MsiRecordSetStringW(row,0,L"Fuxi TSF registration returned HRESULT [1].");
        MsiRecordSetInteger(row,1,hr);
        MsiProcessMessage(session,INSTALLMESSAGE_INFO,row);
        MsiCloseHandle(row);
        return ERROR_INSTALL_FAILURE;
    }
    return ERROR_SUCCESS;
}
}

extern "C" __declspec(dllexport) UINT WINAPI RegisterFuxi(MSIHANDLE s) {return update(s,true);}
extern "C" __declspec(dllexport) UINT WINAPI UnregisterFuxi(MSIHANDLE s) {return update(s,false);}
