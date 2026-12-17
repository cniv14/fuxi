#pragma once
#include <filesystem>
#include <windows.h>

// Installed builds have immutable binaries and dictionaries in Program Files.
// Keep the existing layout for the source checkout and portable packages.
inline std::filesystem::path fuxi_user_dir(const std::filesystem::path& root) {
    std::error_code ec;
    if (!std::filesystem::is_regular_file(root/L"FuxiSettings.exe",ec)) return root;
    std::wstring path(32768, L'\0');
    DWORD n=GetEnvironmentVariableW(L"LOCALAPPDATA",path.data(),static_cast<DWORD>(path.size()));
    if (!n || n>=path.size()) return root;
    path.resize(n);
    auto home=std::filesystem::path(path)/L"Fuxi";
    std::filesystem::create_directories(home/L"data",ec);
    return home;
}
