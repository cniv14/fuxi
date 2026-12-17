// MinGW ships the base ITfLangBarItem but not its button extension.
// ABI and constants follow ctfutb.h and ctffunc.h in the Windows SDK.
constexpr GUID input_mode_item{0x2c77a81e,0x41cc,0x4178,{0xa3,0xa7,0x5f,0x8a,0x98,0x75,0x68,0xe6}};
constexpr GUID button_iid{0x28c7f1d0,0xde25,0x11d2,{0xaf,0xdd,0x00,0x10,0x5a,0x27,0x99,0xb5}};
struct LangButton : ITfLangBarItem {
    virtual HRESULT STDMETHODCALLTYPE OnClick(int, POINT, const RECT*) = 0;
    virtual HRESULT STDMETHODCALLTYPE InitMenu(IUnknown*) = 0;
    virtual HRESULT STDMETHODCALLTYPE OnMenuSelect(UINT) = 0;
    virtual HRESULT STDMETHODCALLTYPE GetIcon(HICON*) = 0;
    virtual HRESULT STDMETHODCALLTYPE GetText(BSTR*) = 0;
};

class ModeButton final : public LangButton, public ITfSource {
    std::atomic<ULONG> refs_{1};
    Com<ITfLangBarItemSink> sink_;
    bool full_ = false;
    bool menu_open_ = false;
    static constexpr auto settings = L"Software\\Fuxi\\Input";
    enum Command : UINT { half_width = 1, full_width, configure };

    static HRESULT open_settings() {
        if (HWND existing = FindWindowW(nullptr, L"伏羲  ·  配置中心  v63")) {
            if (IsIconic(existing)) ShowWindowAsync(existing, SW_RESTORE);
            SetForegroundWindow(existing);
            return S_OK;
        }
        const auto folder = module_path().parent_path();
        std::error_code ec;
        const bool bundled=std::filesystem::is_regular_file(folder/L"FuxiSettings.exe",ec);
        const bool native=std::filesystem::is_regular_file(folder/L"FuxiControl.exe",ec);
        auto launcher = folder / (native ? L"FuxiControl.exe" : bundled ? L"FuxiSettings.exe" : L"configure.cmd");
        if (native && !bundled) {
            std::wstring base(32768, L'\0');
            const DWORD n=GetEnvironmentVariableW(L"LOCALAPPDATA",base.data(),static_cast<DWORD>(base.size()));
            if (n && n<base.size()) {
                base.resize(n);
                const auto installed=std::filesystem::path(base)/L"Programs"/L"Fuxi"/L"FuxiControl.exe";
                if (std::filesystem::is_regular_file(installed,ec)) launcher=installed;
            }
        }
        const auto working=launcher.parent_path();
        SHELLEXECUTEINFOW launch{sizeof(launch)};
        launch.fMask = SEE_MASK_NOASYNC;
        launch.lpFile = launcher.c_str();
        launch.lpDirectory = working.c_str();
        launch.nShow = native || bundled ? SW_SHOWNORMAL : SW_HIDE;
        return ShellExecuteExW(&launch) ? S_OK : HRESULT_FROM_WIN32(GetLastError());
    }

    HRESULT context_menu(POINT pt, const RECT* bounds) {
        if (menu_open_) return S_OK;
        HMENU menu = CreatePopupMenu();
        if (!menu) return E_OUTOFMEMORY;
        // A private owner keeps menu notifications out of the editing app.
        HWND owner = CreateWindowExW(WS_EX_TOOLWINDOW | WS_EX_TOPMOST, L"STATIC", L"伏羲",
                                    WS_POPUP, pt.x, pt.y, 0, 0, nullptr, nullptr, instance, nullptr);
        if (!owner) { DestroyMenu(menu); return E_FAIL; }
        // Tracking runs a nested message loop. The host may deactivate the
        // text service before the selection is returned.
        AddRef();
        menu_open_ = true;
        sync();
        AppendMenuW(menu, MF_STRING, half_width, L"先天　半角符号");
        AppendMenuW(menu, MF_STRING, full_width, L"后天　全角符号");
        CheckMenuRadioItem(menu, half_width, full_width, full_ ? full_width : half_width, MF_BYCOMMAND);
        AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
        AppendMenuW(menu, MF_STRING, configure, L"伏羲配置中心…");
        TPMPARAMS params{sizeof(params)};
        if (bounds) params.rcExclude = *bounds;
        SetForegroundWindow(owner);
        const UINT command = TrackPopupMenuEx(menu, TPM_RETURNCMD | TPM_RIGHTBUTTON | TPM_NONOTIFY |
            TPM_RIGHTALIGN | TPM_BOTTOMALIGN | TPM_WORKAREA, pt.x, pt.y, owner, bounds ? &params : nullptr);
        DestroyMenu(menu);
        DestroyWindow(owner);
        menu_open_ = false;
        HRESULT result = S_OK;
        if (command == configure) result = open_settings();
        else if ((command == full_width && !full_) || (command == half_width && full_)) toggle();
        Release();
        return result;
    }

    void set(bool full) {
        if (full == full_) return;
        full_ = full;
        if (sink_) {
            auto* sink = sink_.get();
            sink->AddRef();
            sink->OnUpdate(0x7); // TF_LBI_ICON | TF_LBI_TEXT | TF_LBI_TOOLTIP
            sink->Release();
        }
    }
public:
    ModeButton() { ++objects; sync(); }
    ~ModeButton() { --objects; }
    bool full() const { return full_; }
    void sync() {
        DWORD value = 0, size = sizeof(value);
        if (RegGetValueW(HKEY_CURRENT_USER, settings, L"FullPunctuation", RRF_RT_REG_DWORD,
                         nullptr, &value, &size) == ERROR_SUCCESS) set(value != 0);
    }
    void toggle() {
        const DWORD value = !full_;
        RegSetKeyValueW(HKEY_CURRENT_USER, settings, L"FullPunctuation", REG_DWORD, &value, sizeof(value));
        set(value != 0);
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid, void** out) override {
        if (!out) return E_POINTER;
        *out = nullptr;
        if (iid == IID_IUnknown || iid == IID_ITfLangBarItem || iid == button_iid)
            *out = static_cast<LangButton*>(this);
        else if (iid == IID_ITfSource) *out = static_cast<ITfSource*>(this);
        else return E_NOINTERFACE;
        AddRef();
        return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override { return ++refs_; }
    ULONG STDMETHODCALLTYPE Release() override {
        const auto count = --refs_;
        if (!count) delete this;
        return count;
    }
    HRESULT STDMETHODCALLTYPE AdviseSink(REFIID iid, IUnknown* unk, DWORD* cookie) override {
        if (!unk || !cookie) return E_POINTER;
        if (iid != IID_ITfLangBarItemSink) return E_NOINTERFACE;
        if (sink_) return CONNECT_E_ADVISELIMIT;
        ITfLangBarItemSink* raw = nullptr;
        HRESULT hr = unk->QueryInterface(iid, reinterpret_cast<void**>(&raw));
        if (FAILED(hr)) return hr;
        sink_.reset(raw);
        *cookie = 1;
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE UnadviseSink(DWORD cookie) override {
        if (cookie != 1 || !sink_) return CONNECT_E_NOCONNECTION;
        sink_.reset();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE GetInfo(TF_LANGBARITEMINFO* info) override {
        if (!info) return E_POINTER;
        *info = {service_id, input_mode_item, 0x10002, 0, L"伏羲"}; // button, shown in tray
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE GetStatus(DWORD* status) override {
        if (!status) return E_POINTER;
        *status = 0;
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE Show(BOOL) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE GetTooltipString(BSTR* out) override {
        if (!out) return E_POINTER;
        *out = SysAllocString(full_ ? L"伏羲 · 后天 · 全角符号（Shift）" : L"伏羲 · 先天 · 半角符号（Shift）");
        return *out ? S_OK : E_OUTOFMEMORY;
    }
    HRESULT STDMETHODCALLTYPE GetText(BSTR* out) override { return GetTooltipString(out); }
    HRESULT STDMETHODCALLTYPE OnClick(int click, POINT pt, const RECT* bounds) override {
        if (click == 1) return context_menu(pt, bounds); // TF_LBI_CLK_RIGHT
        if (click == 2) toggle(); // TF_LBI_CLK_LEFT
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE InitMenu(IUnknown*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE OnMenuSelect(UINT) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE GetIcon(HICON* out) override {
        if (!out) return E_POINTER;
        *out = static_cast<HICON>(LoadImageW(instance, MAKEINTRESOURCEW(full_ ? 101 : 102),
              IMAGE_ICON, GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON), 0));
        return *out ? S_OK : E_FAIL;
    }
};
