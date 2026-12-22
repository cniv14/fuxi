#define WIN32_LEAN_AND_MEAN
#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0a00
#endif
#define NOMINMAX
#include <windows.h>
#include <shellapi.h>
#include <msctf.h>
#include <olectl.h>
#include <initguid.h>
#include <inputscope.h>
#include <rime_api.h>
#include "user_data.h"

#ifndef EVENT_OBJECT_IME_SHOW
#define EVENT_OBJECT_IME_SHOW   0x8027
#define EVENT_OBJECT_IME_HIDE   0x8028
#define EVENT_OBJECT_IME_CHANGE 0x8029
#endif

#include <algorithm>
#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <fstream>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>
#include <set>

namespace {
constexpr CLSID service_id{0x7b1d0d44, 0xc482, 0x47c1, {0xb6, 0x02, 0x43, 0x80, 0x6e, 0x1c, 0x55, 0x19}};
constexpr GUID profile_id{0xf3c3483c, 0xc48c, 0x47c0, {0xba, 0xc1, 0xb7, 0xca, 0x7d, 0x5c, 0x6f, 0x05}};
constexpr LANGID language = MAKELANGID(LANG_CHINESE, SUBLANG_CHINESE_SIMPLIFIED);
constexpr auto name = L"伏羲";
// GUID_TFCAT_TIPCAP_SYSTRAYSUPPORT is absent from older MinGW headers.
constexpr GUID tray_support{0x25504fb4,0x7bab,0x4bc1,{0x9c,0x69,0xcf,0x81,0x89,0x0f,0x0e,0xf5}};
constexpr GUID immersive_support{0x13a016df,0x560b,0x46cd,{0x94,0x7a,0x4c,0x3a,0xf1,0xe0,0xe3,0x5d}};
constexpr auto candidate_class = L"FuxiCandidateWindow";
HINSTANCE instance = nullptr;
std::atomic<long> objects{0};
const char* registration_step = "COM registration";
std::mutex rime_call;
RimeApi* rime = nullptr;
std::atomic<bool> engine_ready{false};
int (*poll_rank)(RimeSessionId) = nullptr;
int (*record_trial)(RimeSessionId, int, const char*) = nullptr;
const char* (*decode_window)(RimeSessionId, size_t, size_t, const char*, int) = nullptr;
int (*learn_export)(RimeSessionId, const char*, const char*, const char*) = nullptr;
int (*phrase_export)(RimeSessionId, const char*, size_t, int, int) = nullptr;
int (*sentence_export)(RimeSessionId,const char*,const char*,int) = nullptr;
int (*contrast_export)(RimeSessionId, const char*) = nullptr;

template <typename T> struct Release {
    void operator()(T* value) const { if (value) value->Release(); }
};
template <typename T> using Com = std::unique_ptr<T, Release<T>>;

std::filesystem::path module_path() {
    std::wstring path(32768, L'\0');
    const auto length = GetModuleFileNameW(instance, path.data(), static_cast<DWORD>(path.size()));
    path.resize(length);
    return path;
}

std::wstring widen(const char* text) {
    if (!text || !*text) return {};
    const int bytes = static_cast<int>(strlen(text));
    const int count = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, text, bytes, nullptr, 0);
    std::wstring result(count, L'\0');
    if (count) MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, text, bytes, result.data(), count);
    return result;
}

std::string utf8(const std::filesystem::path& path) {
    const auto bytes = path.u8string();
    return {bytes.begin(), bytes.end()};
}

bool initialize_engine() {
    if (rime) return true;
    const auto root = module_path().parent_path();
    const auto library = root / L"libfuxi-rime.dll";
    const HMODULE dll = LoadLibraryExW(library.c_str(), nullptr,
            LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
    if (!dll) return false;
    const auto get_api = reinterpret_cast<RimeApi* (*)()>(GetProcAddress(dll, "rime_get_api"));
    const auto configure = reinterpret_cast<int (*)(const char*)>(GetProcAddress(dll, "FuxiRimeConfigure"));
    decode_window = reinterpret_cast<const char* (*)(RimeSessionId, size_t, size_t, const char*, int)>(GetProcAddress(dll, "FuxiRimeWindow"));
    if (get_api && configure && decode_window && configure(utf8(root / L"dicts").c_str())) {
        RimeApi* api = get_api();
        const auto data = utf8(root / L"data");
        const auto user = utf8(fuxi_user_dir(root) / L"data");
        RIME_STRUCT(RimeTraits, traits);
        traits.shared_data_dir = data.c_str();
        traits.user_data_dir = user.c_str();
        traits.app_name = "rime.fuxi_tsf";
        traits.distribution_name = "Fuxi";
        api->setup(&traits);
        api->initialize(&traits);
        // Compile the schema before the first candidate window needs it.
        if (api->start_maintenance) api->start_maintenance(TRUE);
        if (api->join_maintenance_thread) api->join_maintenance_thread();
        poll_rank = reinterpret_cast<int (*)(RimeSessionId)>(GetProcAddress(dll, "FuxiRimePoll"));
        learn_export = reinterpret_cast<int (*)(RimeSessionId, const char*, const char*, const char*)>(
            GetProcAddress(dll, "FuxiRimeLearn"));
        phrase_export = reinterpret_cast<decltype(phrase_export)>(
            GetProcAddress(dll, "FuxiRimeLearnPhrases"));
        sentence_export=reinterpret_cast<decltype(sentence_export)>(GetProcAddress(dll,"FuxiRimeSaveSentence"));
        contrast_export = reinterpret_cast<int (*)(RimeSessionId, const char*)>(GetProcAddress(dll, "FuxiRimeContrast"));
        record_trial = reinterpret_cast<int (*)(RimeSessionId, int, const char*)>(
            GetProcAddress(dll, "FuxiRimeRecordTrial"));
        rime = api;
        return true;
    }
    FreeLibrary(dll);
    return false;
}

DWORD WINAPI warm_engine(void*) {
    std::lock_guard<std::mutex> lock(rime_call);
    engine_ready = initialize_engine();
    return 0;
}

// Bounded, per-context history. The range is used only to check adjacency,
// never to read surrounding text from the editor.
struct CommitRun {
    RimeSessionId session = 0;
    Com<ITfRange> end;
    ULONGLONG time = 0;
    std::vector<std::string> previous;
    std::string code,text;
    int row=0;
    void clear_sentence() { code.clear(); text.clear(); row=0; }

    bool adjacent(TfEditCookie cookie, ITfRange* target) const {
        BOOL empty = FALSE, same = FALSE;
        return end && GetTickCount64()-time <= 8000 &&
            SUCCEEDED(target->IsEmpty(cookie,&empty)) && empty &&
            SUCCEEDED(target->IsEqualStart(cookie,end.get(),TF_ANCHOR_END,&same)) && same;
    }

    void accept(bool adjacent, ITfRange* caret, const std::vector<std::string>& words, bool stop, int ms, int edits,
                const std::string& raw,const std::string& value) {
        if (!adjacent) previous.clear();
        if (!adjacent || raw.empty() || code.size()+raw.size()>100 || text.size()+value.size()>144)
            clear_sentence();
        if (sentence_export && !raw.empty()) {
            code+=raw;
            text+=value;
            std::lock_guard<std::mutex> lock(rime_call);
            int saved=sentence_export(session,code.c_str(),text.c_str(),row);
            if (row && !saved) clear_sentence();
            row=saved;
        }
        if (stop || !caret) clear_sentence();
        const size_t old = previous.size();
        previous.insert(previous.end(),words.begin(),words.end());
        if (!words.empty() && phrase_export) {
            std::string lines;
            for (const auto& word : previous) lines += word + '\n';
            std::lock_guard<std::mutex> lock(rime_call);
            phrase_export(session,lines.c_str(),old,ms,edits);
        }
        end.reset();
        if (stop || !caret || words.empty()) { previous.clear(); return; }
        if (previous.size()>3) previous.erase(previous.begin(),previous.end()-3);
        time = GetTickCount64();
        ITfRange* copy = nullptr;
        if (SUCCEEDED(caret->Clone(&copy))) end.reset(copy);
    }
};

class DocumentEdit final : public ITfEditSession {
public:
    DocumentEdit(ITfContext* context, std::wstring text = {}) : context_(context), text_(std::move(text)) {
        context_->AddRef();
        ++objects;
    }
    ~DocumentEdit() { --objects; }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid, void** out) override {
        *out = nullptr;
        if (iid != IID_IUnknown && iid != IID_ITfEditSession) return E_NOINTERFACE;
        *out = static_cast<ITfEditSession*>(this);
        AddRef();
        return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override { return ++refs_; }
    ULONG STDMETHODCALLTYPE Release() override {
        const auto count = --refs_;
        if (!count) delete this;
        return count;
    }
    HRESULT STDMETHODCALLTYPE DoEditSession(TfEditCookie cookie) override {
        if (text_.empty()) return inspect_scope(cookie);
        // ITfRange::SetText works for every TSF-aware control; ITfInsertAtSelection
        // is only offered by some hosts, so it stays as the fallback.
        TF_SELECTION selection{};
        ULONG fetched = 0;
        if (SUCCEEDED(context_->GetSelection(cookie, TF_DEFAULT_SELECTION, 1, &selection, &fetched)) && fetched) {
            Com<ITfRange> range(selection.range);
            bool adjacent = false;
            if (auto run = run_.lock()) adjacent = range && run->adjacent(cookie,range.get());
            if (range && SUCCEEDED(range->SetText(cookie, 0, text_.c_str(),
                                                  static_cast<LONG>(text_.size())))) {
                // Leave the caret after the committed text, not in front of it.
                range->Collapse(cookie, TF_ANCHOR_END);
                TF_SELECTION caret{};
                caret.range = range.get();
                caret.style.ase = TF_AE_NONE;
                caret.style.fInterimChar = FALSE;
                const bool placed = SUCCEEDED(context_->SetSelection(cookie, 1, &caret));
                if (auto run = run_.lock())
                    run->accept(adjacent,placed ? range.get() : nullptr,words_,stop_,
                                ms_ + (adjacent ? between_ms_ : 0),edits_,code_,sentence_);
                return S_OK;
            }
        }
        ITfInsertAtSelection* raw = nullptr;
        if (FAILED(context_->QueryInterface(IID_ITfInsertAtSelection, reinterpret_cast<void**>(&raw)))) return E_FAIL;
        Com<ITfInsertAtSelection> selection_api(raw);
        const HRESULT hr = selection_api->InsertTextAtSelection(cookie, TF_IAS_NOQUERY, text_.data(),
                                                    static_cast<LONG>(text_.size()), nullptr);
        if (SUCCEEDED(hr)) {
            if (auto run = run_.lock()) run->accept(false,nullptr,words_,true,ms_,edits_,code_,sentence_);
        }
        return hr;
    }
    std::weak_ptr<CommitRun> run_;
    std::vector<std::string> words_;
    std::string code_,sentence_;
    bool stop_ = false;
    int ms_ = 0, edits_ = 0, between_ms_ = 0;
    bool sensitive = false;
    bool has_caret = false;
    RECT caret_rect{};
private:
    HRESULT inspect_scope(TfEditCookie cookie) {
        ITfReadOnlyProperty* raw = nullptr;
        if (FAILED(context_->GetAppProperty(GUID_PROP_INPUTSCOPE, &raw)) || !raw) return S_OK;
        Com<ITfReadOnlyProperty> property(raw);
        TF_SELECTION selection{};
        ULONG fetched = 0;
        if (FAILED(context_->GetSelection(cookie, TF_DEFAULT_SELECTION, 1, &selection, &fetched)) || !fetched) return S_OK;
        Com<ITfRange> range(selection.range);
        ITfContextView* view = nullptr;
        if (SUCCEEDED(context_->GetActiveView(&view)) && view) {
            RECT rect{};
            BOOL clipped = FALSE;
            if (SUCCEEDED(view->GetTextExt(cookie, range.get(), &rect, &clipped))) {
                caret_rect = rect;
                has_caret = true;
            }
            view->Release();
        }
        VARIANT value;
        VariantInit(&value);
        if (SUCCEEDED(property->GetValue(cookie, range.get(), &value)) && value.vt == VT_UNKNOWN && value.punkVal) {
            ITfInputScope* raw_scope = nullptr;
            if (SUCCEEDED(value.punkVal->QueryInterface(IID_ITfInputScope, reinterpret_cast<void**>(&raw_scope)))) {
                Com<ITfInputScope> scope(raw_scope);
                InputScope* items = nullptr;
                UINT count = 0;
                if (SUCCEEDED(scope->GetInputScopes(&items, &count))) {
                    for (UINT i = 0; i < count; ++i) {
                        sensitive |= items[i] == IS_PASSWORD || items[i] == IS_NUMERIC_PASSWORD || items[i] == IS_NUMERIC_PIN;
                    }
                    CoTaskMemFree(items);
                }
            }
        }
        VariantClear(&value);
        return S_OK;
    }
    std::atomic<ULONG> refs_{1};
    Com<ITfContext> context_;
    std::wstring text_;
};

bool protected_field() {
    GUITHREADINFO info{sizeof(info)};
    if (!GetGUIThreadInfo(GetCurrentThreadId(), &info) || !info.hwndFocus) return false;
    wchar_t class_name[32]{};
    GetClassNameW(info.hwndFocus, class_name, ARRAYSIZE(class_name));
    return (_wcsicmp(class_name, L"Edit") == 0 || _wcsnicmp(class_name, L"RichEdit", 8) == 0) &&
        (GetWindowLongPtrW(info.hwndFocus, GWL_STYLE) & ES_PASSWORD);
}

int keycode(WPARAM key) {
    const bool shift = GetKeyState(VK_SHIFT) < 0;
    if (key >= 'A' && key <= 'Z') return (shift != ((GetKeyState(VK_CAPITAL) & 1) != 0)) ? key : key - 'A' + 'a';
    if (key >= '0' && key <= '9' && !shift) return static_cast<int>(key);
    if (key >= VK_NUMPAD0 && key <= VK_NUMPAD9) return '0' + static_cast<int>(key - VK_NUMPAD0);
    switch (key) {
        case VK_DECIMAL: return '.';
        case VK_ADD: return '+';
        case VK_SUBTRACT: return '-';
        case VK_OEM_3: return shift ? '~' : 96;
        case VK_TAB: return 0xff09;
        case VK_SPACE: return ' ';
        case VK_BACK: return 0xff08;
        case VK_DELETE: return 0xffff;
        case VK_HOME: return 0xff50;
        case VK_END: return 0xff57;
        case VK_RETURN: return 0xff0d;
        case VK_ESCAPE: return 0xff1b;
        case VK_LEFT: return 0xff51;
        case VK_UP: return 0xff52;
        case VK_RIGHT: return 0xff53;
        case VK_DOWN: return 0xff54;
        case VK_F6: case VK_F7: case VK_F8: case VK_F9: case VK_F10: return static_cast<int>(key);
        default: {
            BYTE state[256]{};
            wchar_t result[4]{};
            if (!GetKeyboardState(state)) return 0;
            const UINT scan = MapVirtualKeyW(static_cast<UINT>(key), MAPVK_VK_TO_VSC);
            const int size = ToUnicodeEx(static_cast<UINT>(key), scan, state, result, ARRAYSIZE(result), 4,
                                         GetKeyboardLayout(0));
            return size == 1 && result[0] >= 33 && result[0] <= 126 ? result[0] : 0;
        }
    }
}

struct Char {
    std::wstring text;
    size_t begin = 0, end = 0;
};

struct Segment {
    std::wstring scheme, code, text;
    size_t begin = 0, end = 0;
    std::vector<Char> chars;
    bool chosen = false;
    std::string alternative;
    bool locked = false;
};

struct Candidate {
    std::wstring scheme, code, text, full, hint;
    std::vector<Segment> parts;
};

bool is_shift_key(WPARAM key) { return key == VK_SHIFT || key == VK_LSHIFT || key == VK_RSHIFT; }

#include "mode_button.h"

bool symbol_key(int code) {
    return (code >= 33 && code <= 47) || (code >= 58 && code <= 64) ||
           (code >= 91 && code <= 96) || (code >= 123 && code <= 126);
}

struct Punctuation {
    bool double_open = true, single_open = true;
    std::wstring format(int code, bool full) {
        if (!full) return std::wstring(1, wchar_t(code));
        switch (code) {
            case '.': return L"。";
            case '\\': return L"、";
            case '<': return L"《";
            case '>': return L"》";
            case '[': return L"【";
            case ']': return L"】";
            case '$': return L"￥";
            case '^': return L"……";
            case '_': return L"——";
            case 96: return L"·";
            case '"': double_open = !double_open; return double_open ? L"”" : L"“";
            case '\'': single_open = !single_open; return single_open ? L"’" : L"‘";
            default: return std::wstring(1, wchar_t(code + 0xfee0));
        }
    }
};

struct UiConfig {
    int code_size = 12;
    int text_size = 22;
    int menu_size = 20;
    int radius = 12;
    int menu_rows = 8;
    int gap = 16;
    bool show_code = true;
    bool show_tips = true;
    bool color_text = true;
    bool collect_trials = false;
    bool collect_sentences = false;
    bool model_enabled = true;
    int english_case = 0;
    std::wstring text_font = L"Microsoft YaHei UI";
    std::wstring menu_font = L"Microsoft YaHei UI";
    std::wstring code_font = L"Consolas";
    COLORREF background = RGB(30, 30, 32);
    COLORREF menu_background = RGB(38, 38, 41);
    COLORREF foreground = RGB(245, 245, 245);
    COLORREF selection = RGB(52, 92, 86);
    COLORREF accent = RGB(110, 200, 170);
    COLORREF wubi = RGB(240, 176, 96);
    COLORREF pinyin = RGB(110, 220, 180);
    COLORREF english = RGB(130, 170, 255);
    COLORREF literal = RGB(198, 198, 198);
};

// ITfTextInputProcessorEx isn't declared by older MinGW headers.
constexpr GUID processor_ex_iid{0x6e4e2102,0xf9cd,0x433d,{0xb4,0x96,0x30,0x3c,0xe0,0x3a,0x65,0x07}};
struct ProcessorEx : ITfTextInputProcessor {
    virtual HRESULT STDMETHODCALLTYPE ActivateEx(ITfThreadMgr*, TfClientId, DWORD) = 0;
};
void ensure_model_host() {
    HANDLE running=OpenMutexW(SYNCHRONIZE,FALSE,L"Local\\Fuxi.ModelHost.v60");
    if (running) { CloseHandle(running); return; }
    const auto root=module_path().parent_path();
    const auto program=root/L"FuxiModelHost.exe";
    if (GetFileAttributesW(program.c_str())==INVALID_FILE_ATTRIBUTES) return;
    STARTUPINFOW si{sizeof(si)};
    PROCESS_INFORMATION pi{};
    if (CreateProcessW(program.c_str(),nullptr,nullptr,nullptr,FALSE,CREATE_NO_WINDOW,nullptr,
                       root.c_str(),&si,&pi)) {
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
    }
}

class TextService final : public ProcessorEx, public ITfKeyEventSink, public ITfThreadFocusSink {
    HANDLE active_marker_=nullptr;
    void model_focus() {
        if (!active_marker_ || private_ || !config_.model_enabled) return;
        ensure_model_host();
    }
public:
    TextService() { ++objects; }
    ~TextService() { Deactivate(); --objects; }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid, void** out) override {
        *out = nullptr;
        if (iid == IID_IUnknown || iid == IID_ITfTextInputProcessor || iid == processor_ex_iid)
            *out = static_cast<ProcessorEx*>(this);
        else if (iid == IID_ITfKeyEventSink) *out = static_cast<ITfKeyEventSink*>(this);
        else if (iid == IID_ITfThreadFocusSink) *out = static_cast<ITfThreadFocusSink*>(this);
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
    HRESULT STDMETHODCALLTYPE Activate(ITfThreadMgr* manager, TfClientId client) override {
        return ActivateEx(manager, client, 0);
    }
    HRESULT STDMETHODCALLTYPE ActivateEx(ITfThreadMgr* manager, TfClientId client, DWORD flags) override {
        if (flags & TF_TMF_SECUREMODE) private_ = true;
        load_config();
        ITfKeystrokeMgr* sink = nullptr;
        const auto result = manager->QueryInterface(IID_ITfKeystrokeMgr, reinterpret_cast<void**>(&sink));
        if (FAILED(result)) return result;
        keystrokes_.reset(sink);
        client_ = client;
        {
            ITfSource* raw_source = nullptr;
            if (SUCCEEDED(manager->QueryInterface(IID_ITfSource, reinterpret_cast<void**>(&raw_source)))) {
                focus_source_.reset(raw_source);
                focus_source_->AdviseSink(IID_ITfThreadFocusSink, static_cast<ITfThreadFocusSink*>(this), &focus_cookie_);
            }
        }
        const auto advised = keystrokes_->AdviseKeyEventSink(client_, this, TRUE);
        if (FAILED(advised)) {
            keystrokes_.reset();
            Deactivate();
            return advised;
        }
        mode_->sync();
        ITfLangBarItemMgr* items = nullptr;
        if (SUCCEEDED(manager->QueryInterface(IID_ITfLangBarItemMgr, reinterpret_cast<void**>(&items)))) {
            items_.reset(items);
            if (FAILED(items_->AddItem(mode_.get()))) items_.reset();
        }
        if (!engine_ready) {
            HMODULE pinned = nullptr;
            GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_PIN,
                              reinterpret_cast<LPCWSTR>(&warm_engine), &pinned);
            QueueUserWorkItem(warm_engine, nullptr, WT_EXECUTEDEFAULT);
        }
        if (!(flags & TF_TMF_SECUREMODE)) {
            const auto name=L"Local\\Fuxi.Active."+std::to_wstring(GetCurrentThreadId());
            if (!active_marker_) active_marker_=CreateEventW(nullptr,TRUE,TRUE,name.c_str());
            model_focus();
        }
        return advised;
    }
    HRESULT STDMETHODCALLTYPE Deactivate() override {
        if (active_marker_) { CloseHandle(active_marker_); active_marker_=nullptr; }
        run_.reset();
        if (items_) {
            items_->RemoveItem(mode_.get());
            items_.reset();
        }
        if (focus_source_) {
            if (focus_cookie_ != TF_INVALID_COOKIE) focus_source_->UnadviseSink(focus_cookie_);
            focus_cookie_ = TF_INVALID_COOKIE;
            focus_source_.reset();
        }
        if (keystrokes_) {
            keystrokes_->UnadviseKeyEventSink(client_);
            keystrokes_.reset();
        }
        if (popup_) {
            KillTimer(popup_, 1);
            DestroyWindow(popup_);
            popup_ = nullptr;
        }
        if (menu_) { DestroyWindow(menu_); menu_ = nullptr; }
        release_fonts();
        active_context_.reset();
        std::lock_guard<std::mutex> lock(rime_call);
        if (session_) { rime->destroy_session(session_); session_ = 0; }
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnSetFocus(BOOL in_focus) override {
        // Signal activity only. Neither editor text nor credentials cross processes.
        if (auto center=FindWindowW(nullptr,L"伏羲  ·  配置中心  α20"))
            PostMessageW(center,WM_APP+0x345,0,0);
        if (!in_focus) reset();
        else mode_->sync();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnSetThreadFocus() override { mode_->sync(); model_focus(); return S_OK; }
    HRESULT STDMETHODCALLTYPE OnKillThreadFocus() override {
        // Losing the thread focus cancels the composition, so anchors do not survive it.
        reset();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnPreservedKey(ITfContext*, REFGUID, BOOL* eaten) override { *eaten = FALSE; return S_OK; }
    HRESULT STDMETHODCALLTYPE OnKeyUp(ITfContext*, WPARAM key, LPARAM, BOOL* eaten) override {
        *eaten = FALSE;
        if (is_shift_key(key) && shift_down_) {
            const bool tap = !shift_used_ && GetTickCount64() - shift_start_ < 550 &&
                GetKeyState(VK_LBUTTON) >= 0 && GetKeyState(VK_RBUTTON) >= 0 &&
                GetKeyState(VK_CONTROL) >= 0 && GetKeyState(VK_MENU) >= 0;
            shift_down_ = false;
            if (tap) mode_->toggle();
            *eaten = TRUE;
        }
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnTestKeyUp(ITfContext*, WPARAM key, LPARAM, BOOL* eaten) override {
        *eaten = is_shift_key(key) && shift_down_;
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnTestKeyDown(ITfContext*, WPARAM key, LPARAM, BOOL* eaten) override {
        // Shortcuts passed through to the editor may never reach OnKeyDown.
        if (shift_down_ && !is_shift_key(key)) shift_used_ = true;
        const int code = keycode(key);
        const bool alpha = (code >= 'a' && code <= 'z') || (code >= 'A' && code <= 'Z');
        const bool numeric = code >= '0' && code <= '9';
        const bool ctrl = GetKeyState(VK_CONTROL) < 0;
        const bool alt = GetKeyState(VK_MENU) < 0;
        const bool windows = GetKeyState(VK_LWIN) < 0 || GetKeyState(VK_RWIN) < 0;
        const bool commit = composing_ && key == VK_RETURN && ctrl && !alt;
        const bool code_navigation = composing_ && ctrl && !alt && (key == VK_LEFT || key == VK_RIGHT);
        const bool scheme_key = key >= VK_F6 && key <= VK_F10;
        const bool shift = GetKeyState(VK_SHIFT) < 0;
        const bool forced = alpha && composing_ && ctrl && !shift && GetKeyState(VK_RMENU) >= 0 &&
            (alt || std::string_view("ACFNPOSVXYZ").find(static_cast<char>(key)) == std::string_view::npos);
        *eaten = engine_ready && !windows && !protected_field() &&
            ((is_shift_key(key) && !ctrl && !alt) ||
             (code && (composing_ || alpha || numeric || scheme_key || (mode_->full() && symbol_key(code))) &&
              !(key == VK_TAB && shift) && ((!ctrl && !alt) || commit || forced || code_navigation)));
        if (!*eaten && !is_shift_key(key)) run_.reset();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnKeyDown(ITfContext* context, WPARAM key, LPARAM data, BOOL* eaten) override {
        OnTestKeyDown(context, key, data, eaten);
        if (is_shift_key(key)) {
            if (*eaten && !shift_down_) {
                shift_down_ = true;
                shift_used_ = false;
                shift_start_ = GetTickCount64();
            }
            return S_OK;
        }
        if (shift_down_) shift_used_ = true;
        if (!*eaten) return S_OK;
        auto* scope = new (std::nothrow) DocumentEdit(context);
        if (!scope) { *eaten = FALSE; return E_OUTOFMEMORY; }
        HRESULT inspected = E_FAIL;
        context->RequestEditSession(client_, scope, TF_ES_SYNC | TF_ES_READ, &inspected);
        const bool sensitive = scope->sensitive;
        if (scope->has_caret) { last_caret_ = scope->caret_rect; has_caret_ = true; }
        scope->Release();
        if (sensitive) { reset(); *eaten = FALSE; return S_OK; }
        if (key == VK_F10) { private_ = !private_; reset(); *eaten = TRUE; return S_OK; }
        if (active_context_.get() != context) {
            reset();
            context->AddRef();
            active_context_.reset(context);
        }
        std::wstring committed;
        std::string training_code,training_sentence;
        std::vector<std::string> words;
        const int typed = keycode(key);
        const auto now = GetTickCount64();
        if (!composing_) {
            active_ms_ = 0;
            edits_ = 0;
            between_ms_ = run_ && run_->end && now-run_->time <= 5000
                ? static_cast<int>(now-run_->time) : 0;
        } else if (now - last_key_ <= 5000) {
            active_ms_ += static_cast<int>(now-last_key_);
        }
        last_key_ = now;
        if (composing_ && (key == VK_BACK || key == VK_DELETE)) ++edits_;
        {
            std::lock_guard<std::mutex> lock(rime_call);
            if (!composing_)load_config();
            if (!composing_ && session_)
                rime->set_option(session_, "fuxi_model", config_.model_enabled);
            if (!session_) {
                session_ = rime->create_session();
                if (!session_ || !rime->select_schema(session_, "fuxi")) {
                    if (session_) rime->destroy_session(session_);
                    session_ = 0;
                    *eaten = FALSE;
                    return S_OK;
                }
                rime->set_option(session_, "fuxi_model", config_.model_enabled);
                rime->set_option(session_, "fuxi_window", true);
                rime->set_option(session_, "fuxi_private", private_);
            }
            if (!composing_){
                rime->set_option(session_,"fuxi_upper",config_.english_case==1);
                rime->set_option(session_,"fuxi_lower",config_.english_case==2);
                rime->set_option(session_,"fuxi_title",config_.english_case==3);
                rime->set_option(session_,"fuxi_typed",config_.english_case==4);
            }
            if (key >= VK_F6 && key <= VK_F9) {
                if (!composing_) run_.reset();
                if (arrow_choice_) confirm_phrase();
                set_scheme(key);
                highlight_ = 0;
                *eaten = TRUE;
            } else if (composing_ && (key == VK_LEFT || key == VK_RIGHT || key == VK_HOME || key == VK_END)) {
                if (arrow_choice_) confirm_phrase();
                move_code_caret(key, GetKeyState(VK_CONTROL) < 0);
                *eaten = TRUE;
            } else if ((key == VK_UP || key == VK_DOWN) && composing_) {
                if (choose_adjacent(key == VK_DOWN)) show(context);
                *eaten = TRUE;
                return S_OK;
            } else if (key == VK_TAB && composing_) {
                confirm_phrase(true);
                *eaten = TRUE;
            } else if (typed == ';' && composing_) {
                force_break();
                *eaten = TRUE;
            } else if (((key == VK_SPACE || (key == VK_RETURN && GetKeyState(VK_CONTROL) < 0)) && composing_) ||
                       (symbol_key(typed) && !part_of_code(typed))) {
                for (const auto& segment : segments_) {
                    committed += segment.text;
                    if (!private_) {
                        if (segment.scheme == L"raw" || segment.scheme == L"literal" || segment.scheme == L"english")
                            words.emplace_back();
                        else words.push_back(narrow(segment.scheme)+'\t'+narrow(segment.code)+'\t'+narrow(segment.text));
                    }
                }
                if (committed.empty()) committed = widen(rime->get_input(session_));
                if (!private_ && config_.collect_sentences && !segments_.empty() &&
                    std::none_of(segments_.begin(),segments_.end(),[](const auto& s) {
                        return s.scheme==L"raw" || s.scheme==L"literal";
                    })) {
                    if (auto input=rime->get_input(session_)) training_code=input;
                    training_sentence=narrow(committed);
                }
                if (!candidates_.empty()) {
                    const auto current = selected_segment();
                    // Learn only visible selections, never a superseded anchor.
                    for (const auto& part : segments_) {
                        if (part.begin == current.begin) learn(current);
                        else if (part.chosen) learn(part);
                    }
                    if (config_.collect_trials && record_trial && !private_) {
                        record_trial(session_, static_cast<int>(highlight_), narrow(committed).c_str());
                    }
                }
                if (symbol_key(typed)) committed += punctuation_.format(typed, mode_->full());
                if (!private_) {
                    recent_context_ += committed;
                    if (recent_context_.size() > 120) recent_context_.erase(0, recent_context_.size() - 120);
                }
                clear_input();
                set_scheme(VK_F6);
                *eaten = TRUE;
            } else if (key == VK_RETURN && composing_ && GetKeyState(VK_CONTROL) >= 0) {
                // Enter commits the raw code as typed, so unknown spellings pass through.
                const auto raw = rime->get_input(session_);
                if (raw && *raw) {
                    committed = widen(raw);
                    record_raw(committed);
                    clear_input();
                    set_scheme(VK_F6);
                    *eaten = TRUE;
                }
            } else {
                const bool alpha_key = (typed >= 'a' && typed <= 'z') || (typed >= 'A' && typed <= 'Z');
                const bool ctrl_held = GetKeyState(VK_CONTROL) < 0;
                const bool alt_held = GetKeyState(VK_MENU) < 0;
                const bool english_forced = alpha_key && ctrl_held && !alt_held &&
                    (key != 'C' && key != 'V' && key != 'X' && key != 'A' && key != 'Z');
                const bool wubi_forced = alpha_key && ctrl_held && alt_held;
                if (english_forced && scheme_ != VK_F9) set_scheme(VK_F9);
                else if (wubi_forced && scheme_ != VK_F7) set_scheme(VK_F7);
                if (arrow_choice_) confirm_phrase();
                if (typed == 0xff1b) { run_.reset(); clear_input(); *eaten = TRUE; }
                else *eaten = edit_code(typed);
                highlight_ = 0;
            }
            RIME_STRUCT(RimeCommit, output);
            if (rime->get_commit(session_, &output)) {
                words.clear();
                committed = widen(output.text);
                rime->free_commit(&output);
            }
            refresh_layout();
        }
        show(context);
        if (!committed.empty()) {
            auto* edit = new (std::nothrow) DocumentEdit(context, std::move(committed));
            if (!edit) return E_OUTOFMEMORY;
            if (!words.empty() && !private_) {
                if (!run_) run_ = std::make_shared<CommitRun>();
                run_->session = session_;
                edit->run_ = run_;
                edit->words_ = std::move(words);
                edit->code_=std::move(training_code);
                edit->sentence_=std::move(training_sentence);
                edit->stop_ = symbol_key(typed);
                edit->ms_ = active_ms_;
                edit->between_ms_ = between_ms_;
                edit->edits_ = edits_;
            } else run_.reset();
            HRESULT session_result = E_FAIL;
            auto requested = context->RequestEditSession(client_, edit, TF_ES_SYNC | TF_ES_READWRITE, &session_result);
            if (FAILED(requested) || FAILED(session_result)) {
                context->RequestEditSession(client_, edit, TF_ES_ASYNC | TF_ES_READWRITE, &session_result);
            }
            edit->Release();
        }
        return S_OK;
    }

    // Sentence strip: segmented codes above, sentence text below.
    void paint_sentence(HDC target, HWND hwnd) {
        RECT client{};
        GetClientRect(hwnd, &client);
        if (client.right <= 0 || client.bottom <= 0) return;
        HDC dc = CreateCompatibleDC(target);
        HBITMAP bitmap = CreateCompatibleBitmap(target, client.right, client.bottom);
        HGDIOBJ old = SelectObject(dc, bitmap);
        fill(dc, client, config_.background);
        SetBkMode(dc, TRANSPARENT);
        ensure_fonts();
        int x = 10 - scroll_x_;
        for (size_t index = 0; index < segments_.size(); ++index) {
            const int width = segment_width(dc, index);
            draw_segment(dc, index, x, width);
            x += width + gap_after(index);
        }
        // Draw last. The active menu may start several characters before the
        // insertion point, or a replacement can be shorter than its code.
        if (config_.show_code) {
            const int cx = cursor_x_ - scroll_x_;
            const COLORREF ink = caret_ink();
            fill(dc, {cx - 1, code_y_ - 1, cx + 1, text_y_ - 2}, ink);
            for (int row = 0; row < 4; ++row)
                fill(dc, {cx - 4 + row, code_y_ - 5 + row, cx + 4 - row, code_y_ - 4 + row}, ink);
        }
        BitBlt(target, 0, 0, client.right, client.bottom, dc, 0, 0, SRCCOPY);
        SelectObject(dc, old);
        DeleteObject(bitmap);
        DeleteDC(dc);
    }

    // Candidate menu: compact rounded popup under the active phrase.
    void paint_menu(HDC target, HWND hwnd) {
        RECT client{};
        GetClientRect(hwnd, &client);
        if (client.right <= 0 || client.bottom <= 0) return;
        HDC dc = CreateCompatibleDC(target);
        HBITMAP bitmap = CreateCompatibleBitmap(target, client.right, client.bottom);
        HGDIOBJ old = SelectObject(dc, bitmap);
        fill(dc, client, config_.menu_background);
        SetBkMode(dc, TRANSPARENT);
        ensure_fonts();
        const int rows = config_.menu_rows;
        const int total = static_cast<int>(candidates_.size());
        const int start = (static_cast<int>(highlight_) / rows) * rows;
        const int visible = (std::min)(rows, total - start);
        for (int offset = 0; offset < visible; ++offset) {
            const int index = start + offset;
            const int y = 4 + offset * menu_line_;
            if (index == static_cast<int>(highlight_)) {
                rounded_fill(dc, {4, y, client.right - 3, y + menu_line_}, config_.selection, 9);
            }
            const auto& candidate = candidates_[index];
            SetTextColor(dc, config_.foreground);
            SelectObject(dc, menu_font_);
            const int text_y = y + (menu_line_ - menu_text_height_) / 2 - 1;
            TextOutW(dc, 12, text_y, candidate.text.c_str(), static_cast<int>(candidate.text.size()));
            if (config_.show_tips && !candidate.hint.empty()) {
                SelectObject(dc, hint_font_);
                SIZE hint{};
                GetTextExtentPoint32W(dc, candidate.hint.c_str(), static_cast<int>(candidate.hint.size()), &hint);
                SetTextColor(dc, index == static_cast<int>(highlight_) ? config_.accent : config_.literal);
                const int hx = client.right - 12 - hint.cx, hy = y + (menu_line_ - hint_text_height_) / 2 - 1;
                TextOutW(dc, hx, hy, candidate.hint.c_str(), static_cast<int>(candidate.hint.size()));
                if (candidate.hint.size() > candidate.code.size()) {
                    SIZE prefix{};
                    GetTextExtentPoint32W(dc, candidate.hint.c_str(), static_cast<int>(candidate.code.size()), &prefix);
                    rounded_fill(dc, {hx + prefix.cx, hy - 1, hx + hint.cx + 2, hy + hint_text_height_ + 1},
                                 config_.accent, 4);
                    SetTextColor(dc, config_.background);
                    TextOutW(dc, hx + prefix.cx, hy, candidate.hint.c_str() + candidate.code.size(),
                             static_cast<int>(candidate.hint.size() - candidate.code.size()));
                }
            }
        }
        BitBlt(target, 0, 0, client.right, client.bottom, dc, 0, 0, SRCCOPY);
        SelectObject(dc, old);
        DeleteObject(bitmap);
        DeleteDC(dc);
    }

// Test builds exercise the real composition methods against an isolated engine.
#ifndef FUXI_COMPOSITION_TEST
private:
#endif
    const std::wstring& display_text(size_t index) const {
        return segments_[index].text;
    }

    const std::wstring& display_scheme(size_t index) const {
        return segments_[index].scheme;
    }

    int segment_width(HDC dc, size_t index) {
        const auto& segment = segments_[index];
        const auto& text = display_text(index);
        SIZE measured{};
        SelectObject(dc, code_font_);
        GetTextExtentPoint32W(dc, segment.code.c_str(), static_cast<int>(segment.code.size()), &measured);
        const int code_width = config_.show_code ? measured.cx : 0;
        SelectObject(dc, text_font_);
        GetTextExtentPoint32W(dc, text.c_str(), static_cast<int>(text.size()), &measured);
        return std::max(code_width, static_cast<int>(measured.cx));
    }

    COLORREF caret_ink() const {
        auto brightness = [](COLORREF c) {
            return (299 * GetRValue(c) + 587 * GetGValue(c) + 114 * GetBValue(c)) / 1000;
        };
        const int background = brightness(config_.background);
        if (std::abs(background - brightness(config_.accent)) >= 75) return config_.accent;
        return background < 128 ? RGB(255,255,255) : RGB(18,27,41);
    }

    bool contains_caret(size_t index) const {
        const auto& s = segments_[index];
        return caret_code_ >= s.begin && (caret_code_ < s.end || index + 1 == segments_.size());
    }

    int gap_after(size_t i) const {
        if (i<segments_.size() && breaks_.count(segments_[i].end)) return std::max(config_.gap,8);
        return split_prefix_ && i + 1 == lead_.size() ? 0 : config_.gap;
    }

    // Splitting 就|是 to target j must not open a new inter-word gap or
    // move the caret backwards when it reaches the final code position.
    int code_offset(HDC dc, size_t i, int width, int code_width) {
        const auto cut = lead_.size();
        if (!split_prefix_ || !cut || cut >= segments_.size() || (i != cut && i+1 != cut))
            return (width-code_width) / 2;
        const bool right = i == cut;
        const size_t other = right ? cut-1 : cut;
        const int other_width = segment_width(dc, other);
        SelectObject(dc, code_font_);
        const auto& code = segments_[other].code;
        SIZE size{};
        GetTextExtentPoint32W(dc, code.data(), static_cast<int>(code.size()), &size);
        return (width + other_width - code_width - size.cx) / 2 + (right ? size.cx-other_width : 0);
    }

    int code_caret_x(HDC dc, size_t index, int width) {
        const auto& part = segments_[index];
        SelectObject(dc, code_font_);
        SIZE all{}, left{};
        const int at = static_cast<int>(std::min(std::max(caret_code_, part.begin) - part.begin, part.code.size()));
        GetTextExtentPoint32W(dc, part.code.c_str(), static_cast<int>(part.code.size()), &all);
        if (at) GetTextExtentPoint32W(dc, part.code.c_str(), at, &left);
        return code_offset(dc, index, width, all.cx) + left.cx;
    }

    void draw_segment(HDC dc, size_t index, int x, int width) {
        const auto& segment = segments_[index];
        const auto& text = display_text(index);
        const auto& scheme = display_scheme(index);
        const auto color = scheme == L"wubi86" ? config_.wubi : scheme == L"pinyin" ? config_.pinyin :
                           scheme == L"english" ? config_.english : config_.literal;
        if (config_.show_code) {
            SetTextColor(dc, color);
            SelectObject(dc, code_font_);
            SIZE size{};
            GetTextExtentPoint32W(dc, segment.code.c_str(), static_cast<int>(segment.code.size()), &size);
            const int left = x + code_offset(dc, index, width, size.cx);
            if (segment.begin == active_)
                rounded_fill(dc, {left - (split_prefix_ ? 0 : 3), code_y_ - 1, left + size.cx + 3, text_y_ - 2},
                             config_.selection, 5);
            TextOutW(dc, left, code_y_, segment.code.c_str(), static_cast<int>(segment.code.size()));
            if (segment.locked)
                fill(dc, {left, text_y_-3, left+size.cx, text_y_-1}, caret_ink());
        }
        if(breaks_.count(segment.end)){
            const int mark=x+width+gap_after(index)/2;
            fill(dc,{mark-1,code_y_+2,mark+1,text_y_+4},caret_ink());
        }
        SetTextColor(dc, config_.color_text ? color : config_.foreground);
        SelectObject(dc, text_font_);
        SIZE size{};
        GetTextExtentPoint32W(dc, text.c_str(), static_cast<int>(text.size()), &size);
        TextOutW(dc, x + (width - size.cx) / 2, text_y_, text.c_str(), static_cast<int>(text.size()));
        if (segment.begin == active_)
            fill(dc, {x, text_y_ + size.cy, x + width, text_y_ + size.cy + 2}, caret_ink());
    }

    void release_fonts() {
        for (auto font : {&code_font_, &text_font_, &menu_font_, &hint_font_}) {
            if (*font) DeleteObject(*font);
            *font = nullptr;
        }
    }

    std::filesystem::file_time_type config_stamp_{};
    bool load_config() {
        const auto root = module_path().parent_path();
        auto file = fuxi_user_dir(root) / L"ui.ini";
        std::error_code error;
        if (!std::filesystem::is_regular_file(file,error)) file=root/L"ui.ini";
        const auto stamp = std::filesystem::last_write_time(file, error);
        if (!error && stamp == config_stamp_) return false;
        std::ifstream in(file);
        if (in) {
            config_stamp_ = stamp;
            release_fonts();
            std::string line;
            while (std::getline(in, line)) {
                const auto at = line.find('=');
                if (at == std::string::npos) continue;
                std::string key = line.substr(0, at);
                std::string value = line.substr(at + 1);
                while (!key.empty() && (key.back() == ' ' || key.back() == '\r')) key.pop_back();
                while (!value.empty() && (value.front() == ' ' || value.front() == '\t')) value.erase(value.begin());
                while (!value.empty() && (value.back() == ' ' || value.back() == '\r')) value.pop_back();
                if (key == "text_font" || key == "menu_font" || key == "code_font") {
                    auto name = widen(value.c_str());
                    if (!name.empty() && name.size() < LF_FACESIZE) {
                        if (key == "text_font") config_.text_font = name;
                        else if (key == "menu_font") config_.menu_font = name;
                        else config_.code_font = name;
                    }
                    continue;
                }
                if (value.size() == 7 && value.front() == '#' && value.find_first_not_of("0123456789abcdefABCDEF", 1) == std::string::npos) {
                    const auto hex = std::stoul(value.substr(1), nullptr, 16);
                    const auto color = RGB((hex >> 16) & 255, (hex >> 8) & 255, hex & 255);
                    if (key == "background") config_.background = color;
                    else if (key == "menu_background") config_.menu_background = color;
                    else if (key == "foreground") config_.foreground = color;
                    else if (key == "selection") config_.selection = color;
                    else if (key == "accent") config_.accent = color;
                    else if (key == "wubi_color") config_.wubi = color;
                    else if (key == "pinyin_color") config_.pinyin = color;
                    else if (key == "english_color") config_.english = color;
                    else if (key == "literal_color") config_.literal = color;
                    continue;
                }
                int number = 0;
                try { number = std::stoi(value); } catch (...) { continue; }
                if (key == "code_size" && number >= 8 && number <= 40) config_.code_size = number;
                else if (key == "text_size" && number >= 10 && number <= 60) config_.text_size = number;
                else if (key == "menu_size" && number >= 8 && number <= 40) config_.menu_size = number;
                else if (key == "radius" && number >= 0 && number <= 40) config_.radius = number;
                else if (key == "menu_rows" && number >= 3 && number <= 12) config_.menu_rows = number;
                else if (key == "gap" && number >= 0 && number <= 60) config_.gap = number;
                else if (key == "show_code") config_.show_code = number != 0;
                else if (key == "show_tips") config_.show_tips = number != 0;
                else if (key == "color_text") config_.color_text = number != 0;
                else if (key == "collect_trials") config_.collect_trials = number != 0;
                else if (key == "collect_sentences") config_.collect_sentences = number != 0;
                else if (key == "model_enabled") config_.model_enabled = number != 0;
                else if (key == "english_case") config_.english_case = std::clamp(number,0,4);
            }
        }
        return true;
    }

    static void fill(HDC dc, const RECT& area, COLORREF color) {
        HBRUSH brush = CreateSolidBrush(color);
        FillRect(dc, &area, brush);
        DeleteObject(brush);
    }

    static void rounded_fill(HDC dc, const RECT& area, COLORREF color, int diameter) {
        HRGN region = CreateRoundRectRgn(area.left, area.top, area.right, area.bottom, diameter, diameter);
        HBRUSH brush = CreateSolidBrush(color);
        FillRgn(dc, region, brush);
        DeleteObject(brush);
        DeleteObject(region);
    }

    void ensure_fonts() {
        if (!code_font_) {
            code_font_ = CreateFontW(-config_.code_size, 0, 0, 0, FW_NORMAL, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS,
                CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, config_.code_font.c_str());
        }
        if (!text_font_) {
            text_font_ = CreateFontW(-config_.text_size, 0, 0, 0, FW_SEMIBOLD, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS,
                CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, config_.text_font.c_str());
        }
        if (!menu_font_) {
            menu_font_ = CreateFontW(-config_.menu_size, 0, 0, 0, FW_NORMAL, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS,
                CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, config_.menu_font.c_str());
        }
        if (!hint_font_) {
            const auto size = std::min(config_.code_size, config_.menu_size - 2);
            hint_font_ = CreateFontW(-size, 0, 0, 0, FW_NORMAL, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS,
                CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, config_.code_font.c_str());
        }
    }

    static std::string narrow(const std::wstring& value) {
        if (value.empty()) return {};
        const int bytes = WideCharToMultiByte(CP_UTF8, 0, value.c_str(), static_cast<int>(value.size()),
                                              nullptr, 0, nullptr, nullptr);
        std::string result(bytes, '\0');
        WideCharToMultiByte(CP_UTF8, 0, value.c_str(), static_cast<int>(value.size()),
                            result.data(), bytes, nullptr, nullptr);
        return result;
    }

    void record_raw(const std::wstring& text) {
        if (!config_.collect_trials || !record_trial || !session_ || private_) return;
        record_trial(session_, -1, narrow(text).c_str());
    }

    static std::string choice_record(const Segment& part) {
        if (part.scheme == L"raw" || part.scheme == L"literal") return {};
        const auto code = narrow(part.code);
        const auto kind = part.scheme == L"wubi86" && code.size() < 4 ? "short" :
                          part.scheme == L"english" ? "english" : "full";
        return narrow(part.scheme) + '\t' + kind + '\t' + std::to_string(code.size()) + '\t' +
               code + '\t' + narrow(part.text);
    }

    Segment selected_segment() const {
        auto part = candidates_[highlight_].parts.front();
        if (highlight_) part.alternative = choice_record(candidates_.front().parts.front());
        return part;
    }

    void learn(const Segment& segment) {
        if (!learn_export || !session_ || private_) return;
        learn_export(session_, narrow(segment.scheme).c_str(), narrow(segment.code).c_str(),
                     narrow(segment.text).c_str());
        if (contrast_export && !segment.alternative.empty()) {
            const auto chosen = choice_record(segment);
            if (!chosen.empty() && chosen != segment.alternative)
                contrast_export(session_, (chosen + '\x1f' + segment.alternative).c_str());
        }
    }

    void set_scheme(WPARAM key) {
        scheme_ = key;
        rime->set_option(session_, "fuxi_wubi", key == VK_F7);
        rime->set_option(session_, "fuxi_pinyin", key == VK_F8);
        rime->set_option(session_, "fuxi_english", key == VK_F9);
    }

    void reset() {
        run_.reset();
        punctuation_ = {};
        if (popup_) { KillTimer(popup_, 1); ShowWindow(popup_, SW_HIDE); }
        if (menu_) ShowWindow(menu_, SW_HIDE);
        anchored_ = false;
        composing_ = false;
        active_ = 0;
        caret_code_ = 0;
        recent_context_.clear();
        breaks_.clear();
        confirmed_.clear();
        lead_.clear();
        tail_.clear();
        arrow_choice_ = false;
        candidates_.clear();
        segments_.clear();
        highlight_ = 0;
        shift_down_ = false;
        scheme_ = VK_F6;
        active_context_.reset();
        if (!session_) return;
        std::lock_guard<std::mutex> lock(rime_call);
        rime->destroy_session(session_);
        session_ = 0;
    }

    void force_break() {
        if (!caret_code_) return;
        if (arrow_choice_) confirm_phrase();
        breaks_.insert(caret_code_);
        // A deliberate cut inside a previously picked word reopens just that word.
        confirmed_.erase(std::remove_if(confirmed_.begin(),confirmed_.end(),[&](const Segment& part){
            return part.begin<caret_code_ && caret_code_<part.end;
        }),confirmed_.end());
        highlight_=0;
        arrow_choice_=false;
    }

    void confirm_phrase(bool lock=false) {
        if (candidates_.empty()) return;
        auto selected = selected_segment();
        selected.chosen = true;
        selected.locked = lock || selected.locked;
        if (lock) {
            caret_code_=selected.end;
            rime->set_caret_pos(session_,caret_code_);
        }
        auto& fixed = confirmed_;
        fixed.erase(std::remove_if(fixed.begin(), fixed.end(), [&](const Segment& item) {
            return item.end > selected.begin && !(item.locked && item.begin>=selected.end);
        }), fixed.end());
        auto at=std::lower_bound(fixed.begin(),fixed.end(),selected.begin,
            [](const Segment& item,size_t pos){return item.begin<pos;});
        // A word split for editing may have a non-default left half. Keep
        // that text when the new right half is confirmed, without learning
        // the temporary split as a separate selection.
        if (split_prefix_ && !lead_.empty()) {
            const auto& left = lead_.back();
            if (at==fixed.begin() || (at-1)->end<=left.begin) at=fixed.insert(at,left)+1;
        }
        fixed.insert(at,std::move(selected));
        arrow_choice_ = false;
        highlight_ = 0;
    }

    void point_at_code(int x) {
        if (!session_ || !active_context_ || segments_.empty()) return;
        {
            std::lock_guard<std::mutex> lock(rime_call);
            HDC dc = GetDC(popup_);
            auto old = SelectObject(dc, code_font_);
            int origin = 10 - scroll_x_, distance = INT_MAX;
            size_t closest = 0;
            for (size_t i = 0; i < segments_.size(); ++i) {
                const auto& part = segments_[i];
                const int width = segment_width(dc, i);
                SelectObject(dc, code_font_);
                SIZE size{};
                GetTextExtentPoint32W(dc, part.code.data(), static_cast<int>(part.code.size()), &size);
                const int start = origin + code_offset(dc, i, width, size.cx);
                for (size_t j = 0; j <= part.code.size(); ++j) {
                    SIZE left{};
                    if (j) GetTextExtentPoint32W(dc, part.code.data(), static_cast<int>(j), &left);
                    const int delta = std::abs(x - start - static_cast<int>(left.cx));
                    if (delta < distance) { distance = delta; closest = part.begin + j; }
                }
                origin += width + gap_after(i);
            }
            SelectObject(dc, old);
            ReleaseDC(popup_, dc);
            if (arrow_choice_) confirm_phrase();
            caret_code_ = closest;
            rime->set_caret_pos(session_, caret_code_);
            highlight_ = 0;
            refresh_layout();
        }
        show(active_context_.get());
    }

    void move_code_caret(WPARAM key, bool by_word) {
        const auto raw = rime->get_input(session_);
        const size_t length = raw ? strlen(raw) : 0;
        if (key == VK_HOME) caret_code_ = 0;
        else if (key == VK_END) caret_code_ = length;
        else if (key == VK_LEFT) {
            if (caret_code_) --caret_code_;
            if (by_word) {
                for (const auto& part : segments_) {
                    if (part.begin <= caret_code_ && caret_code_ < part.end) { caret_code_ = part.begin; break; }
                }
            }
        } else if (caret_code_ < length) {
            if (by_word) {
                for (const auto& part : segments_) {
                    if (part.begin <= caret_code_ && caret_code_ < part.end) { caret_code_ = part.end - 1; break; }
                }
            }
            ++caret_code_;
        }
        rime->set_caret_pos(session_, caret_code_);
        highlight_ = 0;
    }

    bool part_of_code(int typed) const {
        if (!composing_) return false;
        if (typed == 96) return true; // Explicit segmentation.
        const char* input = rime->get_input(session_);
        if (typed == '.' && input && caret_code_ && caret_code_ <= strlen(input) &&
            input[caret_code_-1] >= '0' && input[caret_code_-1] <= '9') return true;
        if (mode_->full()) return false;
        if (std::string_view("+.-_@:/?=&#%").find(char(typed)) == std::string_view::npos) return false;
        return scheme_ == VK_F9 || (!segments_.empty() &&
            (segments_.back().scheme == L"english" || segments_.back().scheme == L"literal"));
    }

    bool edit_code(int typed) {
        const char* input = rime->get_input(session_);
        std::string raw = input ? input : "";
        size_t position = std::min(caret_code_, raw.size()), removed = 0, added = 0;
        if ((typed==0xff08 || typed==0xffff) && breaks_.erase(position)) return true;
        if (typed == 0xff08) {
            if (!position) return !raw.empty();
            --position;
            removed = 1;
        } else if (typed == 0xffff) {
            if (position == raw.size()) return !raw.empty();
            removed = 1;
        } else if (typed >= 33 && typed < 127 &&
                   std::string_view("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789`+.-_@:/?=&#%").find(static_cast<char>(typed)) != std::string_view::npos) {
            if (raw.size() >= 256) return true;
            added = 1;
        } else {
            return false;
        }
        // Only Tab locks survive edits before their spans. Editing the span
        // itself releases it, so a stale choice never covers changed code.
        confirmed_.erase(std::remove_if(confirmed_.begin(), confirmed_.end(), [&](const Segment& item) {
            return item.end>position && !(item.locked && item.begin>=position+removed);
        }), confirmed_.end());
        for (auto& item:confirmed_) if(item.begin>=position+removed) {
            item.begin=item.begin+added-removed;
            item.end=item.end+added-removed;
            for(auto& c:item.chars){c.begin=c.begin+added-removed;c.end=c.end+added-removed;}
        }
        std::set<size_t> moved;
        for(auto cut:breaks_) {
            if(cut>position)cut=cut+added-removed;
            if(cut)moved.insert(cut);
        }
        breaks_.swap(moved);
        raw.replace(position, removed, added, static_cast<char>(typed));
        caret_code_ = position + added;
        if (raw.empty()) clear_input();
        else {
            rime->set_input(session_, raw.c_str());
            rime->set_caret_pos(session_, caret_code_);
        }
        return true;
    }

    bool choose_adjacent(bool down) {
        const auto count = candidates_.size();
        if (count < 2) return false;
        highlight_ = (highlight_ + (down ? 1 : count - 1)) % count;
        arrow_choice_ = highlight_ != 0;
        show_selection();
        if (arrow_choice_) preview_suffix();
        return true;
    }

    void clear_input() {
        rime->clear_composition(session_);
        caret_code_ = 0;
        breaks_.clear();
        confirmed_.clear();
        lead_.clear();
        tail_.clear();
        arrow_choice_ = false;
        candidates_.clear();
        segments_.clear();
        highlight_ = 0;
        anchored_ = false;
        composing_ = false;
    }

    void show_selection() {
        segments_ = lead_;
        if (!candidates_.empty()) {
            const auto& parts = candidates_[highlight_].parts;
            segments_.insert(segments_.end(), parts.begin(), parts.end());
        }
        segments_.insert(segments_.end(), tail_.begin(), tail_.end());
    }

    // Only the selected first word is fixed. Decode the remainder using its
    // text as context while leaving the visible menu and its trial intact.
    void preview_suffix() {
        if (candidates_.empty() || !session_) return;
        const auto input = rime->get_input(session_);
        const auto length = tail_.empty() ? (input ? strlen(input) : 0) : tail_.front().begin;
        const auto& selected = candidates_[highlight_].parts.front();
        if (selected.end >= length) return;
        lead_.push_back(selected);
        const auto options = candidates_from(selected.end, length, config_.model_enabled && !private_ ? 4 : 0);
        lead_.pop_back();
        if (options.empty()) return;
        segments_ = lead_;
        segments_.push_back(selected);
        const auto& rest = options.front().parts;
        segments_.insert(segments_.end(), rest.begin(), rest.end());
        segments_.insert(segments_.end(),tail_.begin(),tail_.end());
    }

    std::vector<Candidate> candidates_from(size_t start, size_t stop, int rank = 0,
                                           const std::wstring& preferred = L"", char* status = nullptr) {
        std::vector<Candidate> menu;
        std::wstring history = recent_context_;
        if (rank && !private_) for (const auto& part : lead_) history += part.text;
        std::string context = rank && !private_ ? narrow(history) : "";
        if (rank == 3 && !private_) context += '\x1f' + narrow(preferred);
        const std::string data(decode_window(session_, start, stop, context.c_str(), rank));
        if (status) *status = data.size() >= 2 && data[1] == '\x1e' ? data[0] : 0;
        size_t position = 0;
        while (position < data.size()) {
            const auto end = data.find('\x1e', position);
            if (end == std::string::npos) break;
            std::vector<std::string> fields;
            for (size_t at = position;;) {
                const auto separator = data.find('\x1f', at);
                if (separator == std::string::npos || separator >= end) {
                    fields.push_back(data.substr(at, end - at));
                    break;
                }
                fields.push_back(data.substr(at, separator - at));
                at = separator + 1;
            }
            if (fields.size() == 6 && fields[0] == "A") {
                menu.push_back({widen(fields[1].c_str()), widen(fields[2].c_str()),
                                       widen(fields[3].c_str()), widen(fields[4].c_str()), widen(fields[5].c_str()), {}});
            } else if (fields.size() == 6 && fields[0] == "S" && !menu.empty()) {
                menu.back().parts.push_back({widen(fields[1].c_str()), widen(fields[2].c_str()),
                    widen(fields[3].c_str()), std::stoull(fields[4]), std::stoull(fields[5])});
            } else if (fields.size() == 4 && fields[0] == "T" && !menu.empty() && !menu.back().parts.empty()) {
                menu.back().parts.back().chars.push_back({widen(fields[1].c_str()),
                    std::stoull(fields[2]), std::stoull(fields[3])});
            }
            position = end + 1;
        }
        const auto invalid = std::remove_if(menu.begin(), menu.end(),
            [](const Candidate& item) { return item.parts.empty(); });
        menu.erase(invalid, menu.end());
        return menu;
    }

    void refresh_layout() {
        split_prefix_ = false;
        candidates_.clear();
        lead_.clear();
        tail_.clear();
        const char* current = session_ ? rime->get_input(session_) : nullptr;
        const std::string raw = current ? current : "";
        composing_ = !raw.empty();
        caret_code_ = std::min(caret_code_, raw.size());
        if (!composing_) { anchored_ = false; segments_.clear(); return; }

        std::vector<Segment> baseline;
        std::vector<Candidate> sentence;
        size_t sentence_start = raw.size();
        bool ranked = false;
        auto decode_gap = [&](size_t begin, size_t end) {
            if (begin >= end) return;
            const bool whole = config_.model_enabled && !private_ &&
                               end == raw.size() && end - begin >= 4;
            if (whole) lead_ = baseline;
            char status = 0;
            auto menu = candidates_from(begin, end, whole ? 2 : 0, L"", &status);
            if (whole) lead_.clear();
            if (menu.empty()) {
                auto value = widen(raw.substr(begin, end - begin).c_str());
                baseline.push_back({L"raw", value, value, begin, end});
            } else {
                const auto& parts = menu.front().parts;
                baseline.insert(baseline.end(), parts.begin(), parts.end());
                if (whole && status) {
                    sentence_start = begin;
                    ranked = status == 'R';
                    sentence = std::move(menu);
                }
            }
        };
        auto append_gap=[&](size_t begin,size_t end){
            for(auto at=breaks_.upper_bound(begin);at!=breaks_.end() && *at<end;++at){
                decode_gap(begin,*at);
                begin=*at;
            }
            decode_gap(begin,end);
        };
        size_t from = 0;
        for (size_t i = 0; i < confirmed_.size(); ++i) {
            const auto& anchor = confirmed_[i];
            append_gap(from, anchor.begin);
            auto match = anchor;
            // Preserve what was picked, not an artificial boundary after it.
            // Re-check the original prefix on every edit: yi + j can grow
            // into 就是 and deleting j returns to the chosen 就.
            auto limit = i + 1 < confirmed_.size() ? confirmed_[i+1].begin : raw.size();
            auto cut=breaks_.lower_bound(anchor.end);
            if(cut!=breaks_.end())limit=std::min(limit,*cut);
            if (!anchor.locked && anchor.end < limit && (anchor.scheme == L"wubi86" || anchor.scheme == L"pinyin")) {
                const auto paths = candidates_from(anchor.begin, limit);
                for (const auto& option : paths) {
                    const auto& first = option.parts.front();
                    if (first.scheme != anchor.scheme || first.text.compare(0, anchor.text.size(), anchor.text) != 0 ||
                        first.end < anchor.end || option.hint.size() > first.code.size()) continue;
                    if (first.end > anchor.end && first.text.size() > anchor.text.size()) {
                        match = first;
                        match.chosen = true;
                    }
                    break;
                }
            }
            from = match.end;
            baseline.push_back(std::move(match));
        }
        append_gap(from, raw.size());
        const auto position = std::min(caret_code_, raw.size() - 1);
        size_t focus = 0;
        while (focus + 1 < baseline.size() && baseline[focus].end <= position) ++focus;
        // Character-level re-editing is only valid for real internal code
        // spans. Never guess the split of a canonical four-key Wubi word.
        if (caret_code_ < raw.size() && !baseline[focus].locked && baseline[focus].chars.size() > 1) {
            const auto& original = baseline[focus];
            const auto& spans = original.chars;
            const auto it = std::find_if(spans.begin()+1, spans.end(), [&](const Char& c) {
                return c.begin <= position && position < c.end;
            });
            if (it != spans.end()) {
                auto slice = [&](auto first, auto last) {
                    Segment s;
                    s.scheme = original.scheme;
                    s.begin = first->begin;
                    s.end = (last-1)->end;
                    s.code = widen(raw.substr(s.begin, s.end-s.begin).c_str());
                    s.chars.assign(first, last);
                    for (const auto& c : s.chars) s.text += c.text;
                    return s;
                };
                auto left = slice(spans.begin(), it);
                auto right = slice(it, spans.end());
                baseline[focus] = std::move(left);
                ++focus;
                baseline.insert(baseline.begin()+focus, std::move(right));
                split_prefix_ = true;
            }
        }
        size_t stop = baseline[focus].chosen ? baseline[focus].end : raw.size();
        auto cut=breaks_.upper_bound(baseline[focus].begin);
        if(cut!=breaks_.end())stop=std::min(stop,*cut);
        for (size_t index = focus + 1; index < baseline.size(); ++index) {
            if (baseline[index].chosen) { stop = std::min(stop, baseline[index].begin); break; }
        }
        if (!ranked && caret_code_ == raw.size() && position >= 2 && position - baseline[focus].begin < 2 && !baseline[focus].chosen) {
            for (size_t index = focus; index > 0 && !baseline[index - 1].chosen; --index) {
                if(breaks_.count(baseline[index].begin))break;
                if (baseline[index - 1].begin != raw.size() - 3) continue;
                const auto partial = candidates_from(baseline[index - 1].begin, stop);
                if (std::any_of(partial.begin(), partial.end(), [](const Candidate& item) {
                    return item.scheme == L"wubi86" && item.hint.size() > item.code.size();
                })) focus = index - 1;
                break;
            }
        }
        active_ = baseline[focus].begin;
        lead_.assign(baseline.begin(), baseline.begin() + focus);
        for (const auto& segment : baseline) if (segment.begin >= stop) tail_.push_back(segment);
        const auto& fixed = baseline[focus];
        if (active_ == sentence_start) candidates_ = std::move(sentence);
        else if (active_ > sentence_start || split_prefix_)
            candidates_ = candidates_from(active_, stop, 3);
        else candidates_ = candidates_from(active_, stop, fixed.chosen ? 3 : 1);
        if (fixed.chosen || split_prefix_ || (ranked && active_ > sentence_start)) {
            // Project the entire winning continuation onto the local menu.
            // Matching the first word alone discards the reranked suffix.
            Candidate projected{fixed.scheme, fixed.code, fixed.text, {}, fixed.code, {}};
            for (size_t i = focus; i < baseline.size() && baseline[i].begin < stop; ++i) {
                projected.parts.push_back(baseline[i]);
                projected.full += baseline[i].text;
            }
            const auto found = std::find_if(candidates_.begin(), candidates_.end(), [&](const Candidate& item) {
                return item.scheme == fixed.scheme && item.text == fixed.text && item.parts.front().end == fixed.end;
            });
            if (found == candidates_.end()) candidates_.insert(candidates_.begin(), std::move(projected));
            else {
                projected.hint = found->hint;
                *found = std::move(projected);
                std::rotate(candidates_.begin(), found, found + 1);
            }
        }
        if (candidates_.empty()) {
            auto value = widen(raw.substr(active_, stop - active_).c_str());
            candidates_.push_back({L"raw", value, value, value, L"", {{L"raw", value, value, active_, stop}}});
        }
        if (highlight_ >= candidates_.size()) highlight_ = 0;
        show_selection();
    }

    void measure() {
        HDC dc = GetDC(nullptr);
        ensure_fonts();
        SIZE measured{};
        int x = 10, right = 0, widest = 0;
        active_x_ = 10;
        HGDIOBJ previous_font = SelectObject(dc, code_font_);
        TEXTMETRICW metrics{};
        GetTextMetricsW(dc, &metrics);
        code_y_ = 9;
        text_y_ = config_.show_code ? code_y_ + metrics.tmHeight + 3 : 5;
        SelectObject(dc, text_font_);
        GetTextMetricsW(dc, &metrics);
        sentence_height_ = text_y_ + metrics.tmHeight + 6;
        for (size_t i = 0; i < segments_.size(); ++i) {
            const int width = segment_width(dc, i);
            if (segments_[i].begin == active_) active_x_ = x;
            if (contains_caret(i)) {
                cursor_x_ = x + (config_.show_code ? code_caret_x(dc, i, width) : width / 2);
            }
            x += width + gap_after(i);
            right = x;
        }
        sentence_width_ = right - config_.gap + 10;
        const int rows = config_.menu_rows;
        const int total = static_cast<int>(candidates_.size());
        const int start = (static_cast<int>(highlight_) / rows) * rows;
        const int visible = (std::min)(rows, (std::max)(0, total - start));
        SelectObject(dc, menu_font_);
        GetTextMetricsW(dc, &metrics);
        menu_text_height_ = metrics.tmHeight;
        SelectObject(dc, hint_font_);
        GetTextMetricsW(dc, &metrics);
        hint_text_height_ = metrics.tmHeight;
        menu_line_ = std::max(menu_text_height_, hint_text_height_) + 5;
        for (int offset = 0; offset < visible; ++offset) {
            const auto& candidate = candidates_[start + offset];
            SIZE hint{};
            SelectObject(dc, menu_font_);
            GetTextExtentPoint32W(dc, candidate.text.c_str(), static_cast<int>(candidate.text.size()), &measured);
            if (config_.show_tips && !candidate.hint.empty()) {
                SelectObject(dc, hint_font_);
                GetTextExtentPoint32W(dc, candidate.hint.c_str(), static_cast<int>(candidate.hint.size()), &hint);
                hint.cx += 12;
            }
            widest = (std::max)(widest, static_cast<int>(measured.cx + hint.cx));
        }
        menu_width_ = std::max(config_.show_tips ? 122 : 72, widest + 24);
        menu_height_ = (std::max)(1, visible) * menu_line_ + 7;
        SelectObject(dc, previous_font);
        ReleaseDC(nullptr, dc);
    }

    static LRESULT CALLBACK window_proc(HWND hwnd, UINT message, WPARAM wp, LPARAM lp) {
        auto* service = static_cast<TextService*>(GetPropW(hwnd, L"Fuxi.Service"));
        switch (message) {
            case WM_ERASEBKGND: return 1;
            case WM_MOUSEACTIVATE: return MA_NOACTIVATE;
            case WM_LBUTTONDOWN:
                if (service && !GetPropW(hwnd, L"Fuxi.Menu"))
                    service->point_at_code(static_cast<short>(LOWORD(lp)));
                return 0;
            case WM_NCDESTROY:
                if (service) {
                    if (hwnd == service->popup_) service->popup_ = nullptr;
                    if (hwnd == service->menu_) service->menu_ = nullptr;
                    RemovePropW(hwnd, L"Fuxi.Service");
                    RemovePropW(hwnd, L"Fuxi.Menu");
                }
                break;
            case WM_WINDOWPOSCHANGED: {
                const auto flags = reinterpret_cast<WINDOWPOS*>(lp)->flags;
                if (flags & SWP_HIDEWINDOW) NotifyWinEvent(EVENT_OBJECT_IME_HIDE, hwnd, OBJID_CLIENT, CHILDID_SELF);
                else if (flags & SWP_SHOWWINDOW) NotifyWinEvent(EVENT_OBJECT_IME_SHOW, hwnd, OBJID_CLIENT, CHILDID_SELF);
                else if (!(flags & SWP_NOMOVE) || !(flags & SWP_NOSIZE))
                    NotifyWinEvent(EVENT_OBJECT_IME_CHANGE, hwnd, OBJID_CLIENT, CHILDID_SELF);
                break;
            }
            case WM_PAINT: {
                PAINTSTRUCT paint_state;
                HDC dc = BeginPaint(hwnd, &paint_state);
                if (service) {
                    if (GetPropW(hwnd, L"Fuxi.Menu")) service->paint_menu(dc, hwnd);
                    else service->paint_sentence(dc, hwnd);
                }
                EndPaint(hwnd, &paint_state);
                return 0;
            }
            case WM_TIMER:
                if (wp == 1) TextService::on_timer(hwnd, 0, 0, 0);
                return 0;
        }
        return DefWindowProcW(hwnd, message, wp, lp);
    }

    void round_region(HWND hwnd, int width, int height) {
        HRGN region = CreateRoundRectRgn(0, 0, width + 1, height + 1,
                                        (std::max)(1, config_.radius), (std::max)(1, config_.radius));
        SetWindowRgn(hwnd, region, TRUE);
    }

    bool ensure_window(HWND editor) {
        static std::once_flag registered;
        std::call_once(registered, [] {
            WNDCLASSEXW type{sizeof(type)};
            type.lpfnWndProc = window_proc;
            type.hInstance = instance;
            type.hCursor = LoadCursorW(nullptr, MAKEINTRESOURCEW(32512));
            type.lpszClassName = candidate_class;
            RegisterClassExW(&type);
        });
        if (!popup_) {
            popup_ = CreateWindowExW(WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TOPMOST, candidate_class, L"",
                WS_POPUP, 0, 0, 0, 0, editor, nullptr, instance, nullptr);
            if (!popup_) return false;
            SetPropW(popup_, L"Fuxi.Service", this);
        }
        if (!menu_) {
            menu_ = CreateWindowExW(WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TOPMOST, candidate_class, L"",
                WS_POPUP, 0, 0, 0, 0, editor, nullptr, instance, nullptr);
            if (!menu_) return false;
            SetPropW(menu_, L"Fuxi.Service", this);
            SetPropW(menu_, L"Fuxi.Menu", this);
        }
        return true;
    }

    void show(ITfContext* context) {
        if (segments_.empty()) {
            if (popup_) { KillTimer(popup_, 1); ShowWindow(popup_, SW_HIDE); }
            if (menu_) ShowWindow(menu_, SW_HIDE);
            return;
        }
        HWND editor = nullptr;
        ITfContextView* view = nullptr;
        if (SUCCEEDED(context->GetActiveView(&view))) {
            view->GetWnd(&editor);
            view->Release();
        }
        if (!editor) editor = GetFocus();
        if (!ensure_window(editor)) return;
        measure();
        GUITHREADINFO info{sizeof(info)};
        POINT position{20, 45};
        if (has_caret_) {
            position = {last_caret_.left, last_caret_.bottom + 6};
        } else if (GetGUIThreadInfo(GetCurrentThreadId(), &info) && info.hwndCaret) {
            position = {info.rcCaret.left, info.rcCaret.bottom + 6};
            ClientToScreen(info.hwndCaret, &position);
        } else if (editor) {
            ClientToScreen(editor, &position);
        }
        // Anchor once for the whole composition. Reserve a full page even
        // when only one row exists so later pages never push the sentence up.
        if (!anchored_) {
            MONITORINFO monitor{sizeof(monitor)};
            GetMonitorInfoW(MonitorFromPoint(position, MONITOR_DEFAULTTONEAREST), &monitor);
            work_ = monitor.rcWork;
            origin_ = position;
            const int height = sentence_height_ + 3 + config_.menu_rows * menu_line_ + 7;
            if (position.y + height > work_.bottom) {
                const LONG above = (has_caret_ ? last_caret_.top : position.y - 26) - height - 5;
                origin_.y = std::max(work_.top, above);
            }
            anchored_ = true;
        }
        position = origin_;
        const auto& work = work_;
        sentence_width_ = std::min<int>(sentence_width_, work.right - work.left);
        scroll_x_ = std::max(0, cursor_x_ + 10 - sentence_width_);
        position.x = std::clamp(position.x, work.left, std::max(work.left, work.right - sentence_width_));
        SetWindowPos(popup_, HWND_TOPMOST, position.x, position.y, sentence_width_, sentence_height_,
                     SWP_NOACTIVATE | SWP_SHOWWINDOW);
        round_region(popup_, sentence_width_, sentence_height_);
        if (candidates_.empty()) {
            KillTimer(popup_, 1);
            ShowWindow(menu_, SW_HIDE);
            InvalidateRect(popup_, nullptr, FALSE);
            return;
        }
        int menu_x = position.x + active_x_ - scroll_x_ - 10;
        const int menu_y = position.y + sentence_height_ + 3;
        menu_x = std::clamp<int>(menu_x, work.left, std::max(work.left, work.right - menu_width_));
        SetWindowPos(menu_, HWND_TOPMOST, menu_x, menu_y, menu_width_, menu_height_,
                     SWP_NOACTIVATE | SWP_SHOWWINDOW);
        round_region(menu_, menu_width_, menu_height_);
        InvalidateRect(popup_, nullptr, FALSE);
        InvalidateRect(menu_, nullptr, FALSE);
        SetTimer(popup_, 1, 50, nullptr);
    }

    static void CALLBACK on_timer(HWND hwnd, UINT, UINT_PTR, DWORD) {
        auto* service = static_cast<TextService*>(GetPropW(hwnd, L"Fuxi.Service"));
        if (!service || !service->session_ || !service->active_context_ || protected_field() || !poll_rank) return;
        {
            std::unique_lock<std::mutex> lock(rime_call, std::try_to_lock);
            if (!lock || !poll_rank(service->session_)) return;
            // Refreshing the candidate graph must not look like the user ended the
            // composition, or the next keystroke would fall through to the document.
            const bool composing = service->composing_;
            if (service->arrow_choice_) service->preview_suffix();
            else service->refresh_layout();
            service->composing_ = composing || service->composing_;
        }
        service->show(service->active_context_.get());
    }

    std::atomic<ULONG> refs_{1};
    Com<ITfKeystrokeMgr> keystrokes_;
    Com<ModeButton> mode_{new ModeButton};
    Com<ITfLangBarItemMgr> items_;
    Com<ITfSource> focus_source_;
    Punctuation punctuation_;
    ULONGLONG shift_start_ = 0;
    ULONGLONG last_key_ = 0;
    int active_ms_ = 0, edits_ = 0, between_ms_ = 0;
    Com<ITfContext> active_context_;
    std::shared_ptr<CommitRun> run_;
    TfClientId client_ = 0;
    DWORD focus_cookie_ = TF_INVALID_COOKIE;
    RimeSessionId session_ = 0;
    HWND popup_ = nullptr;
    HWND menu_ = nullptr;
    RECT last_caret_{};
    bool has_caret_ = false;
    HFONT code_font_ = nullptr;
    HFONT text_font_ = nullptr;
    HFONT menu_font_ = nullptr;
    HFONT hint_font_ = nullptr;
    bool composing_ = false;
    bool private_ = false;
    bool laying_out_ = false;
    bool shift_down_ = false;
    bool shift_used_ = false;
    WPARAM scheme_ = VK_F6;
    std::vector<Segment> confirmed_, lead_, tail_, segments_;
    std::set<size_t> breaks_;
    std::vector<Candidate> candidates_;
    UiConfig config_;
    int code_y_ = 5;
    int text_y_ = 21;
    int menu_line_ = 24;
    int menu_text_height_ = 20;
    int hint_text_height_ = 12;
    size_t highlight_ = 0;
    size_t active_ = 0;
    bool arrow_choice_ = false;
    bool split_prefix_ = false;
    size_t caret_code_ = 0;
    std::wstring recent_context_;
    bool anchored_ = false;
    RECT work_{};
    POINT origin_{};
    int active_x_ = 10, cursor_x_ = 10, scroll_x_ = 0;
    int sentence_width_ = 160;
    int sentence_height_ = 52;
    int menu_width_ = 140;
    int menu_height_ = 32;
};

class Factory final : public IClassFactory {
public:
    Factory() { ++objects; }
    ~Factory() { --objects; }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid, void** out) override {
        *out = nullptr;
        if (iid != IID_IUnknown && iid != IID_IClassFactory) return E_NOINTERFACE;
        *out = static_cast<IClassFactory*>(this);
        AddRef();
        return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override { return ++refs_; }
    ULONG STDMETHODCALLTYPE Release() override {
        const auto count = --refs_;
        if (!count) delete this;
        return count;
    }
    HRESULT STDMETHODCALLTYPE CreateInstance(IUnknown* outer, REFIID iid, void** out) override {
        *out = nullptr;
        if (outer) return CLASS_E_NOAGGREGATION;
        auto* service = new (std::nothrow) TextService;
        if (!service) return E_OUTOFMEMORY;
        const auto result = service->QueryInterface(iid, out);
        service->Release();
        return result;
    }
    HRESULT STDMETHODCALLTYPE LockServer(BOOL lock) override { if (lock) ++objects; else --objects; return S_OK; }
private:
    std::atomic<ULONG> refs_{1};
};

std::wstring registry_path() {
    wchar_t guid[40]{};
    StringFromGUID2(service_id, guid, ARRAYSIZE(guid));
    return std::wstring(L"Software\\Classes\\CLSID\\") + guid;
}

HRESULT register_com() {
    const auto path = registry_path() + L"\\InprocServer32";
    HKEY key = nullptr;
    auto status = RegCreateKeyExW(HKEY_CURRENT_USER, path.c_str(), 0, nullptr, 0, KEY_WRITE, nullptr, &key, nullptr);
    if (status != ERROR_SUCCESS) return HRESULT_FROM_WIN32(status);
    const auto file = module_path().wstring();
    status = RegSetValueExW(key, nullptr, 0, REG_SZ, reinterpret_cast<const BYTE*>(file.c_str()),
                            static_cast<DWORD>((file.size() + 1) * sizeof(wchar_t)));
    constexpr wchar_t apartment[] = L"Apartment";
    if (status == ERROR_SUCCESS) status = RegSetValueExW(key, L"ThreadingModel", 0, REG_SZ,
                                                         reinterpret_cast<const BYTE*>(apartment), sizeof(apartment));
    RegCloseKey(key);
    return HRESULT_FROM_WIN32(status);
}

HRESULT profiles(bool install) {
    const HRESULT initialized = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    if (FAILED(initialized) && initialized != RPC_E_CHANGED_MODE) return initialized;
    ITfInputProcessorProfiles* raw_profiles = nullptr;
    ITfCategoryMgr* raw_categories = nullptr;
    if (install) registration_step = "creating TSF profile manager";
    HRESULT hr = CoCreateInstance(CLSID_TF_InputProcessorProfiles, nullptr, CLSCTX_INPROC_SERVER,
        IID_ITfInputProcessorProfiles, reinterpret_cast<void**>(&raw_profiles));
    if (SUCCEEDED(hr)) {
        if (install) registration_step = "creating TSF category manager";
        hr = CoCreateInstance(CLSID_TF_CategoryMgr, nullptr, CLSCTX_INPROC_SERVER,
            IID_ITfCategoryMgr, reinterpret_cast<void**>(&raw_categories));
    }
    if (SUCCEEDED(hr) && install) {
        registration_step = "registering the TSF text service";
        hr = raw_profiles->Register(service_id);
        if (SUCCEEDED(hr)) {
            registration_step = "adding the Chinese language profile";
            const auto icon = module_path().wstring();
            hr = raw_profiles->AddLanguageProfile(service_id, language, profile_id, name,
                static_cast<ULONG>(wcslen(name)), icon.c_str(), static_cast<ULONG>(icon.size()), 0);
        }
        if (SUCCEEDED(hr)) {
            registration_step = "registering the TSF keyboard category";
            hr = raw_categories->RegisterCategory(service_id, GUID_TFCAT_TIP_KEYBOARD, service_id);
            if (SUCCEEDED(hr)) hr = raw_categories->RegisterCategory(service_id, tray_support, service_id);
            if (SUCCEEDED(hr)) hr = raw_categories->RegisterCategory(service_id, immersive_support, service_id);
        }
        if (SUCCEEDED(hr)) {
            registration_step = "enabling the profile for this Windows user";
            hr = raw_profiles->EnableLanguageProfile(service_id, language, profile_id, TRUE);
        }
    }
    if (SUCCEEDED(hr) && !install) {
        raw_categories->UnregisterCategory(service_id, immersive_support, service_id);
        raw_categories->UnregisterCategory(service_id, tray_support, service_id);
        raw_categories->UnregisterCategory(service_id, GUID_TFCAT_TIP_KEYBOARD, service_id);
        raw_profiles->RemoveLanguageProfile(service_id, language, profile_id);
        hr = raw_profiles->Unregister(service_id);
    }
    if (raw_categories) raw_categories->Release();
    if (raw_profiles) raw_profiles->Release();
    if (SUCCEEDED(initialized)) CoUninitialize();
    return hr;
}
}

extern "C" BOOL WINAPI DllMain(HINSTANCE module, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) instance = module;
    return TRUE;
}
extern "C" __declspec(dllexport) HRESULT WINAPI DllGetClassObject(REFCLSID id, REFIID iid, void** out) {
    *out = nullptr;
    if (id != service_id) return CLASS_E_CLASSNOTAVAILABLE;
    auto* factory = new (std::nothrow) Factory;
    if (!factory) return E_OUTOFMEMORY;
    const auto result = factory->QueryInterface(iid, out);
    factory->Release();
    return result;
}
extern "C" __declspec(dllexport) HRESULT WINAPI DllCanUnloadNow() { return objects ? S_FALSE : S_OK; }
extern "C" __declspec(dllexport) const char* FuxiRegistrationStep() { return registration_step; }
extern "C" __declspec(dllexport) HRESULT WINAPI DllRegisterServer() {
    HRESULT result = register_com();
    if (SUCCEEDED(result)) result = profiles(true);
    if (FAILED(result)) {
        profiles(false);
        RegDeleteTreeW(HKEY_CURRENT_USER, registry_path().c_str());
    }
    return result;
}
extern "C" __declspec(dllexport) HRESULT WINAPI DllUnregisterServer() {
    const HRESULT result = profiles(false);
    RegDeleteTreeW(HKEY_CURRENT_USER, registry_path().c_str());
    return result;
}
