#include <rime/common.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/menu.h>
#include <rime/registry.h>
#include <rime/segmentation.h>
#include <rime/service.h>
#include <rime/translation.h>
#include <rime/translator.h>

#include <boost/property_tree/json_parser.hpp>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <sstream>
#include <unordered_map>
#include "learned_phrases.h"

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include "user_choices.h"
#include "../windows/user_data.h"
#endif

extern "C" {
void* fuxi_create();
void fuxi_english_case(void*,int);
void fuxi_destroy(void* engine);
int fuxi_load(void* engine, const char* scheme, const char* path);
int fuxi_load_style(void* engine, const char* path);
int fuxi_decode(void* engine, const char* raw, size_t start, const char* scheme);
int fuxi_decode_menu(void* engine, const char* raw, size_t start, const char* scheme);
int fuxi_decode_phrases(void* engine, const char* raw, size_t start, const char* scheme,
                        const fuxi::PhraseIndex* phrases);
int fuxi_decode_at(void* engine, const char* raw, size_t start, const char* scheme, size_t position);
const char* fuxi_result(void* engine);
}

namespace {
std::mutex decoder_mutex;
std::unique_ptr<void, decltype(&fuxi_destroy)> decoder(nullptr, fuxi_destroy);
void set_english(const rime::Context* context) {
    fuxi_english_case(decoder.get(),context->get_option("fuxi_upper")?1:
        context->get_option("fuxi_lower")?2:context->get_option("fuxi_title")?3:
        context->get_option("fuxi_typed")?4:0);
}
#ifdef _WIN32
std::unique_ptr<UserChoices> user_choices;
#endif

struct RankState {
    struct Selection { std::string chosen, alternative; };
    std::mutex mutex;
    std::string requested, returned;
    std::unordered_map<std::string, double> scores;
    std::chrono::steady_clock::time_point retry_after{};
    bool pending = false;
    bool dirty = false;
    std::unordered_map<size_t, Selection> selected;
    // Snapshot of the last candidate decision, kept for the trial recorder.
    struct TrialItem {
        std::string scheme, code, text, full;
        double decoder = 0.0;
        double model = 0.0;
    };
    std::vector<TrialItem> trial_items;
    std::string trial_input, trial_context, trial_scheme;
    // One snapshot per scoring mode. The suffix menu and its full-sentence
    // preview are queried consecutively but have independent row orders.
    struct MenuOrder { std::string key; std::vector<std::string> rows; };
    MenuOrder sentence_order, local_order;
    // Scores for the trailing phrase menu shown by the TSF candidate window.
    std::string trailing_requested, trailing_returned;
    std::unordered_map<std::string, double> trailing_scores;
    std::chrono::steady_clock::time_point trailing_retry_after{};
    bool trailing_pending = false;
    bool trailing_dirty = false;
};

std::mutex state_mutex;
std::unordered_map<const rime::Context*, std::weak_ptr<RankState>> rank_states;

struct Request {
    std::shared_ptr<RankState> state;
    std::string key, payload;
    std::vector<std::string> paths;
    bool learning = false;
    bool trailing = false;
};

#ifdef _WIN32
DWORD WINAPI score_request(void* opaque) {
    std::unique_ptr<Request> request(static_cast<Request*>(opaque));
    wchar_t user[257]{};
    DWORD user_size = 257, received = 0;
    double scores[16]{};
    const auto size = static_cast<DWORD>((request->learning ? 1 : request->paths.size()) * sizeof(double));
    bool success = GetUserNameW(user, &user_size);
    if (success) {
        const std::wstring pipe = std::wstring(L"\\\\.\\pipe\\Fuxi.GGUF.v2.") + user;
        success = CallNamedPipeW(pipe.c_str(), request->payload.data(),
            static_cast<DWORD>(request->payload.size()), scores, size, &received,
            1500) && received == size;
    }
    if (request->learning) return 0;
    std::lock_guard<std::mutex> lock(request->state->mutex);
    auto& state = *request->state;
    if (request->trailing) {
        state.trailing_pending = false;
        if (!success) {
            state.trailing_retry_after = std::chrono::steady_clock::now() + std::chrono::seconds(1);
            return 0;
        }
        state.trailing_returned = request->key;
        state.trailing_scores.clear();
        for (size_t i = 0; i < request->paths.size(); ++i) {
            if (std::isfinite(scores[i])) state.trailing_scores.emplace(request->paths[i], scores[i]);
        }
        state.trailing_dirty = true;
        return 0;
    }
    state.pending = false;
    state.dirty = success;
    if (!success) {
        state.retry_after = std::chrono::steady_clock::now() + std::chrono::seconds(1);
        return 0;
    }
    state.returned = request->key;
    state.scores.clear();
    for (size_t i = 0; i < request->paths.size(); ++i) {
        if (std::isfinite(scores[i])) state.scores.emplace(request->paths[i], scores[i]);
    }
    return 0;
}

bool send_request(std::unique_ptr<Request> request) {
    if (request->payload.size() > 4096) return false;
    // Keep the callback valid if the host releases its TSF object during a request.
    HMODULE library = nullptr;
    GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_PIN,
                      reinterpret_cast<LPCWSTR>(&score_request), &library);
    if (!QueueUserWorkItem(score_request, request.get(), WT_EXECUTEDEFAULT)) return false;
    request.release();
    return true;
}
#endif

std::unordered_map<std::string, double> local_scores(const std::shared_ptr<RankState>& state,
    const std::string& key, const std::string& history, const std::vector<std::string>& paths,
    const std::vector<std::string>& records) {
    std::lock_guard<std::mutex> lock(state->mutex);
    state->requested = key;
    if (state->returned == key) return state->scores;
#ifdef _WIN32
    if (!state->pending && !paths.empty() && std::chrono::steady_clock::now() >= state->retry_after) {
        auto request = std::make_unique<Request>();
        request->state = state;
        request->key = key;
        request->payload = history;
        request->paths = paths;
        for (size_t i = 0; i < paths.size(); ++i) request->payload += '\0' + paths[i] + '\x1f' + records[i];
        state->pending = send_request(std::move(request));
    }
#endif
    return {};
}

std::unordered_map<std::string, double> window_scores(const std::shared_ptr<RankState>& state,
        const std::string& key, const std::string& history, const std::vector<std::string>& paths,
        const std::vector<std::string>& records) {
    std::lock_guard<std::mutex> lock(state->mutex);
    state->trailing_requested = key;
    if (state->trailing_returned == key) return state->trailing_scores;
#ifdef _WIN32
    if (!state->trailing_pending && paths.size() > 1 && std::chrono::steady_clock::now() >= state->trailing_retry_after) {
        auto request = std::make_unique<Request>();
        request->state = state;
        request->key = key;
        request->payload = history;
        request->paths = paths;
        request->trailing = true;
        for (size_t i = 0; i < paths.size(); ++i) request->payload += '\0' + paths[i] + '\x1f' + records[i];
        state->trailing_pending = send_request(std::move(request));
    }
#endif
    return {};
}

// The beam can contain several continuations for one local choice. Collapse
// those only after the complete sentences have competed on the same scale.
std::string path_features(const boost::property_tree::ptree& segments,double score){
    int raw=0,en=0,wb=0;
    for (const auto& part:segments) {
        const auto scheme=part.second.get<std::string>("scheme");
        raw+=scheme=="raw";en+=scheme=="english";wb+=scheme=="wubi86";
    }
    return '\x1d'+std::to_string(score)+","+std::to_string(segments.size())+","+
           std::to_string(raw)+","+std::to_string(en)+","+std::to_string(wb);
}

struct SentenceBatch {
    using Tree = boost::property_tree::ptree;
    std::vector<std::string> texts, records;

    SentenceBatch(const Tree& decoded, const std::string& input) {
        for (const auto& entry : decoded.get_child("sentences")) {
            const auto& segments = entry.second.get_child("segments");
            std::string full, record;
            for (const auto& part : segments) {
                const auto& edge = part.second;
                const auto text = edge.get<std::string>("text");
                const auto scheme = edge.get<std::string>("scheme");
                full += text;
                if (scheme == "literal" || scheme == "raw") continue;
                const auto begin = edge.get<size_t>("begin");
                const auto length = edge.get<size_t>("end") - begin;
                if (!record.empty()) record += '\x1e';
                record += scheme + '\t' + edge.get<std::string>("type") + '\t' + std::to_string(length) +
                          '\t' + input.substr(begin, length) + '\t' + text;
            }
            texts.push_back(full);
            record+=path_features(segments,entry.second.get<double>("score"));
            records.push_back(std::move(record));
        }
    }

    void promote(Tree& decoded, const std::unordered_map<std::string, double>& scores) const {
        if (scores.empty()) return;
        std::vector<std::pair<double, const Tree*>> ranked;
        size_t i = 0;
        for (const auto& entry : decoded.get_child("sentences")) {
            auto score = scores.find(texts[i++]);
            if (score != scores.end())
                ranked.emplace_back(entry.second.get<double>("score") + 0.8 * score->second, &entry.second);
        }
        std::stable_sort(ranked.begin(), ranked.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
        Tree menu;
        std::set<std::string> seen;
        auto append = [&](const Tree& path) {
            const auto& first = path.get_child("segments").front().second;
            auto key = first.get<std::string>("scheme") + '\t' + first.get<std::string>("end") +
                       '\t' + first.get<std::string>("text");
            if (seen.insert(key).second) menu.push_back({"", path});
        };
        for (const auto& item : ranked) append(*item.second);
        for (const auto& item : decoded.get_child("menu")) append(item.second);
        decoded.get_child("menu").swap(menu);
    }
};

class PhraseCandidate final : public rime::SimpleCandidate {
public:
    PhraseCandidate(size_t start, size_t end, const std::string& text, const std::string& scheme,
                    const std::string& kind, const std::string& code, std::string full_text)
        : SimpleCandidate("fuxi", start, end, text, scheme, code), full(std::move(full_text)), scheme_(scheme) {
        if (scheme != "raw" && scheme != "literal") {
            const auto span = end - start;
            record = scheme + '\t' + kind + '\t' + std::to_string(span) + '\t' + code.substr(0, span) + '\t' + text;
        }
    }
    std::string full;
    std::string record;
    const std::string& scheme() const { return scheme_; }
private:
    std::string scheme_;
};

std::shared_ptr<RankState> state_for(const rime::Context* context) {
    std::lock_guard<std::mutex> lock(state_mutex);
    const auto found = rank_states.find(context);
    return found == rank_states.end() ? nullptr : found->second.lock();
}

std::string history_before(const rime::Context* context, size_t start) {
    std::string history;
    for (const auto& record : context->commit_history()) {
        if (record.type == "fuxi") history += record.text;
    }
    if (history.size() > 512) history.clear();
    for (const auto& preceding : context->composition()) {
        if (preceding.end > start || preceding.end == preceding.start) break;
        if (auto fixed = preceding.GetSelectedCandidate()) history += fixed->text();
    }
    return history;
}

class ParallelTranslator : public rime::Translator {
public:
    explicit ParallelTranslator(const rime::Ticket& ticket)
        : Translator(ticket), context_(engine_->context()), rank_(std::make_shared<RankState>()) {
        std::lock_guard<std::mutex> lock(state_mutex);
        rank_states[context_] = rank_;
        connection_ = context_->commit_notifier().connect([this](rime::Context* context) { on_commit(context); });
    }

    ~ParallelTranslator() override {
        std::lock_guard<std::mutex> lock(state_mutex);
        const auto found = rank_states.find(context_);
        if (found != rank_states.end() && found->second.lock() == rank_) rank_states.erase(found);
    }

    rime::an<rime::Translation> Query(const std::string& input,
                                      const rime::Segment& segment) override {
        if (!segment.HasTag("abc") || input.empty()) return nullptr;
        const auto* context = engine_->context();
        const char* scheme = context->get_option("fuxi_wubi") ? "wubi86" :
                             context->get_option("fuxi_pinyin") ? "pinyin" :
                             context->get_option("fuxi_english") ? "english" : "";
        auto choices = rime::New<rime::FifoTranslation>();
        boost::property_tree::ptree result;
        try {
            std::lock_guard<std::mutex> lock(decoder_mutex);
            set_english(context);
            if (!decoder || !fuxi_decode(decoder.get(), input.c_str(), 0, scheme)) return nullptr;
            std::istringstream data(fuxi_result(decoder.get()));
            boost::property_tree::read_json(data, result);
        } catch (const std::exception&) {
            return nullptr;
        }
        std::vector<rime::an<PhraseCandidate>> candidates;
        // TSF owns the editable gaps and their history. Avoid sending a
        // competing, unanchored request for the same keystroke.
        if (context->get_option("fuxi_model") && !context->get_option("fuxi_private") &&
            !context->get_option("fuxi_window") && result.get_child("sentences").size() > 1) {
            SentenceBatch batch(result, input);
            const auto history = history_before(context, segment.start);
            const auto key = history + '\0' + input + '\0' + scheme;
            batch.promote(result, local_scores(rank_, key, history, batch.texts, batch.records));
        }
        for (const auto& entry : result.get_child("menu")) {
            const auto& path = entry.second;
            const auto& edges = path.get_child("segments");
            if (edges.empty()) continue;
            const auto& edge = edges.front().second;
            const auto end = edge.get<size_t>("end");
            const auto type = edge.get<std::string>("scheme");
            std::string full;
            for (const auto& phrase : edges) full += phrase.second.get<std::string>("text");
            auto candidate = rime::New<PhraseCandidate>(segment.start, segment.start + end,
                edge.get<std::string>("text"), type, edge.get<std::string>("type"), input, full);
            candidate->set_quality(path.get<double>("score"));
            candidates.push_back(candidate);
        }
        for (const auto& candidate : candidates) choices->Append(candidate);
        return choices->exhausted() ? nullptr : choices;
    }

private:
    void on_commit(rime::Context* context) {
        std::lock_guard<std::mutex> lock(rank_->mutex);
#ifdef _WIN32
        if (!rank_->selected.empty() && !context->get_option("fuxi_private")) {
            auto request = std::make_unique<Request>();
            request->learning = true;
            request->payload = "\x01" "fuxi-learn";
            for (const auto& segment : context->composition()) {
                const auto tracked = rank_->selected.find(segment.start);
                if (tracked == rank_->selected.end()) continue;
                const auto selected = std::dynamic_pointer_cast<PhraseCandidate>(segment.GetSelectedCandidate());
                if (selected && tracked->second.chosen == selected->record) {
                    std::string data = '\0' + tracked->second.chosen;
                    if (!tracked->second.alternative.empty()) data += '\x1f' + tracked->second.alternative;
                    if (request->payload.size() + data.size() <= 4096) request->payload += data;
                }
            }
            if (request->payload.find('\0') != std::string::npos) send_request(std::move(request));
        }
#endif
        rank_->selected.clear();
        rank_->returned.clear();
    }

    rime::Context* context_;
    std::shared_ptr<RankState> rank_;
    boost::signals2::scoped_connection connection_;
};
}

void fuxi_register_translator() {
    rime::Registry::instance().Register("fuxi_parallel_translator", new rime::Component<ParallelTranslator>);
}

extern "C" RIME_DLL int FuxiRimeConfigure(const char* directory) {
    try {
        const auto root = std::filesystem::u8path(directory);
        std::unique_ptr<void, decltype(&fuxi_destroy)> next(fuxi_create(), fuxi_destroy);
        if (!next) return 0;
        std::vector<std::filesystem::path> tables;
        std::set<std::string> disabled;
        auto writable = root;
#ifdef _WIN32
        const auto package = root.parent_path();
        const auto home = fuxi_user_dir(package);
        if (home!=package) writable = home / "dicts";
#endif
        std::ifstream options(writable / "schemes.disabled");
        for (std::string id; std::getline(options, id);) {
            if (!id.empty() && id.back() == '\r') id.pop_back();
            disabled.insert(id);
        }
        auto append = [&](const std::filesystem::path& dir) {
            for (const auto& entry : std::filesystem::directory_iterator(dir)) {
                const auto& file = entry.path();
                if (!entry.is_regular_file() || file.extension() != ".tsv" ||
                    disabled.count(file.stem().u8string())) continue;
                if (dir!=writable && std::filesystem::is_regular_file(writable/file.filename())) continue;
                tables.push_back(file);
            }
        };
        append(root);
        if (writable!=root && std::filesystem::is_directory(writable)) append(writable);
        if (tables.empty()) return 0;
        std::sort(tables.begin(), tables.end());
        for (const auto& table : tables) {
            const auto scheme = table.stem().u8string();
            const auto file = table.u8string();
            if (!fuxi_load(next.get(), scheme.c_str(), file.c_str())) return 0;
        }
        const auto style = root.parent_path() / "data" / "style-model.tsv";
        if (std::filesystem::is_regular_file(style)) fuxi_load_style(next.get(), style.u8string().c_str());
        std::lock_guard<std::mutex> lock(decoder_mutex);
#ifdef _WIN32
        const auto parent = package.parent_path();
        const auto profile = (home==package && std::filesystem::is_directory(parent / "models") ? parent : home) / "profile.sqlite3";
        auto choices = std::make_unique<UserChoices>();
        choices->open(profile);
        user_choices = std::move(choices);
#endif
        decoder = std::move(next);
        return 1;
    } catch (const std::exception&) {
        return 0;
    }
}

extern "C" RIME_DLL int FuxiRimePoll(RimeSessionId id) {
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return 0;
    auto* context = session->context();
    const auto state = state_for(context);
    if (!state) return 0;
    bool window_ready;
    {
        std::lock_guard<std::mutex> lock(state->mutex);
        if (!state->dirty && !state->trailing_dirty) return 0;
        window_ready = state->trailing_dirty;
        state->dirty = false;
        state->trailing_dirty = false;
    }
    if (window_ready) return 1;
    if (context->composition().empty() || context->composition().back().selected_index != 0) return 0;
    return context->RefreshNonConfirmedComposition();
}

extern "C" RIME_DLL void FuxiRimeNoteChoice(RimeSessionId id) {
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return;
    const auto* context = session->context();
    if (context->get_option("fuxi_private") || context->composition().empty()) return;
    const auto state = state_for(context);
    const auto& segment = context->composition().back();
    const auto selected = std::dynamic_pointer_cast<PhraseCandidate>(segment.GetSelectedCandidate());
    if (!state || !selected || selected->record.empty() || !segment.menu) return;
    auto alternative = std::dynamic_pointer_cast<PhraseCandidate>(segment.menu->GetCandidateAt(0));
    std::lock_guard<std::mutex> lock(state->mutex);
    state->selected[selected->start()] = RankState::Selection{selected->record,
        alternative && selected != alternative ? alternative->record : ""};
}

extern "C" RIME_DLL const char* FuxiRimePreview(RimeSessionId id) {
    thread_local std::string preview;
    preview.clear();
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return preview.c_str();
    const auto* context = session->context();
    auto candidate = std::dynamic_pointer_cast<PhraseCandidate>(context->GetSelectedCandidate());
    if (!candidate) preview = context->GetCommitText();
    else {
        for (const auto& segment : context->composition()) {
            if (segment.start >= candidate->start()) break;
            if (auto fixed = segment.GetSelectedCandidate()) preview += fixed->text();
        }
        preview += candidate->full;
    }
    return preview.c_str();
}

extern "C" RIME_DLL const char* FuxiRimeTrailing(RimeSessionId id) {
    thread_local std::string payload;
    payload.clear();
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return payload.c_str();
    const auto* context = session->context();
    const std::string input = context->input();
    if (input.empty()) return payload.c_str();
    const char* scheme = context->get_option("fuxi_wubi") ? "wubi86" :
                         context->get_option("fuxi_pinyin") ? "pinyin" :
                         context->get_option("fuxi_english") ? "english" : "";
    struct Item {
        std::string text, full;
        double score;
    };
    std::vector<Item> items;
    {
        std::lock_guard<std::mutex> lock(decoder_mutex);
        set_english(context);
        if (!decoder || !fuxi_decode(decoder.get(), input.c_str(), 0, scheme)) return payload.c_str();
        try {
            boost::property_tree::ptree result;
            std::istringstream data(fuxi_result(decoder.get()));
            boost::property_tree::read_json(data, result);
            // Each item is the trailing phrase and the sentence it would complete.
            for (const auto& entry : result.get_child("last")) {
                items.push_back({entry.second.get<std::string>("text"),
                                 entry.second.get<std::string>("full"),
                                 entry.second.get<double>("score")});
            }
        } catch (const std::exception&) {
            return payload.c_str();
        }
    }
    if (items.empty()) return payload.c_str();

    std::unordered_map<std::string, double> scores;
    const auto state = state_for(context);
    if (state && context->get_option("fuxi_model") && !context->get_option("fuxi_private")) {
        // Reuse the scores the translator already requested for this input; a separate
        // pipe round trip per keystroke would block the session.
        std::lock_guard<std::mutex> lock(state->mutex);
        scores = state->scores;
    }
    if (!scores.empty()) {
        std::stable_sort(items.begin(), items.end(), [&scores](const Item& a, const Item& b) {
            const auto left = scores.find(a.full), right = scores.find(b.full);
            if (left == scores.end() || right == scores.end()) return left != scores.end();
            return a.score + 0.8 * left->second > b.score + 0.8 * right->second;
        });
    }
    for (const auto& item : items) {
        payload += item.text;
        payload += '\x1f';
        payload += item.full;
        payload += '\x1e';
    }
    return payload.c_str();
}

extern "C" RIME_DLL const char* FuxiRimeDiagnostics(RimeSessionId id) {
    thread_local std::string info;
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) { info = "state=0"; return info.c_str(); }
    const auto state = state_for(session->context());
    if (!state) { info = "state=0"; return info.c_str(); }
    std::lock_guard<std::mutex> lock(state->mutex);
    info = "state=1 trailing_pending=" + std::to_string(state->trailing_pending ? 1 : 0) +
           " trailing_scores=" + std::to_string(state->trailing_scores.size()) +
           " trailing_returned=" + std::to_string(state->trailing_returned.size()) +
           " rank_scores=" + std::to_string(state->scores.size());
    return info.c_str();
}

extern "C" RIME_DLL const char* FuxiRimeLayout(RimeSessionId id) {
    // Structured payload for the candidate window: S rows describe the segmented
    // sentence, C rows describe the trailing phrase menu.
    thread_local std::string payload;
    payload.clear();
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return payload.c_str();
    const auto* context = session->context();
    const std::string input = context->input();
    if (input.empty()) return payload.c_str();
    const char* scheme = context->get_option("fuxi_wubi") ? "wubi86" :
                         context->get_option("fuxi_pinyin") ? "pinyin" :
                         context->get_option("fuxi_english") ? "english" : "";
    struct Item {
        std::string text, full, scheme, code;
        double score;
    };
    std::vector<Item> items;
    {
        std::lock_guard<std::mutex> lock(decoder_mutex);
        set_english(context);
        if (!decoder || !fuxi_decode(decoder.get(), input.c_str(), 0, scheme)) return payload.c_str();
        try {
            boost::property_tree::ptree result;
            std::istringstream data(fuxi_result(decoder.get()));
            boost::property_tree::read_json(data, result);
            const auto& beam = result.get_child("beam");
            if (!beam.empty()) {
                for (const auto& entry : beam.begin()->second.get_child("segments")) {
                    const auto begin = entry.second.get<size_t>("begin");
                    const auto end = entry.second.get<size_t>("end");
                    payload += "S\x1f";
                    payload += entry.second.get<std::string>("scheme");
                    payload += '\x1f';
                    payload += input.substr(begin, end - begin);
                    payload += '\x1f';
                    payload += entry.second.get<std::string>("text");
                    payload += '\x1f';
                    payload += std::to_string(begin);
                    payload += '\x1f';
                    payload += std::to_string(end);
                    payload += '\x1e';
                }
            }
            for (const auto& entry : result.get_child("last")) {
                const auto begin = entry.second.get<size_t>("begin");
                const auto end = entry.second.get<size_t>("end");
                std::string text = entry.second.get<std::string>("text");
                if (begin == 0 && end == input.size()) text = entry.second.get<std::string>("full");
                items.push_back({text,
                                 entry.second.get<std::string>("full"),
                                 entry.second.get<std::string>("scheme"),
                                 input.substr(begin, end - begin),
                                 entry.second.get<double>("score")});
            }
        } catch (const std::exception&) {
            return payload.c_str();
        }
    }
    std::unordered_map<std::string, double> scores;
    const auto state = state_for(context);
    if (state && context->get_option("fuxi_model") && !context->get_option("fuxi_private")) {
        std::lock_guard<std::mutex> lock(state->mutex);
        scores = state->scores;
    }
    if (!scores.empty()) {
        std::stable_sort(items.begin(), items.end(), [&scores](const Item& a, const Item& b) {
            const auto left = scores.find(a.full), right = scores.find(b.full);
            if (left == scores.end() || right == scores.end()) return left != scores.end();
            return a.score + 0.8 * left->second > b.score + 0.8 * right->second;
        });
    }
    if (state) {
        // Cache the decision snapshot so the TSF can report the full trial later.
        std::lock_guard<std::mutex> lock(state->mutex);
        state->trial_items.clear();
        for (const auto& item : items) {
            const auto found = scores.find(item.full);
            state->trial_items.push_back({item.scheme, item.code, item.text, item.full, item.score,
                                          found == scores.end() ? 0.0 : found->second});
        }
        state->trial_input = input;
        state->trial_context = history_before(context, input.size());
        state->trial_scheme = scheme;
    }
    for (const auto& item : items) {
        const auto found = scores.find(item.full);
        payload += "C\x1f";
        payload += item.scheme;
        payload += '\x1f';
        payload += item.code;
        payload += '\x1f';
        payload += item.text;
        payload += '\x1f';
        payload += item.full;
        payload += '\x1f';
        payload += std::to_string(item.score);
        payload += '\x1f';
        payload += std::to_string(found == scores.end() ? 0.0 : found->second);
        payload += '\x1e';
    }
    return payload.c_str();
}

extern "C" RIME_DLL const char* FuxiRimeAt(RimeSessionId id, size_t position) {
    // Candidates for one position only: the next phrase the decoder may pick.
    thread_local std::string payload;
    payload.clear();
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return payload.c_str();
    const auto* context = session->context();
    const std::string input = context->input();
    if (input.empty()) return payload.c_str();
    const char* scheme = context->get_option("fuxi_wubi") ? "wubi86" :
                         context->get_option("fuxi_pinyin") ? "pinyin" :
                         context->get_option("fuxi_english") ? "english" : "";
    struct AtItem {
        std::string scheme, code, text, full;
        size_t begin = 0, end = 0;
        double score = 0.0;
    };
    std::vector<AtItem> items;
    {
        std::lock_guard<std::mutex> lock(decoder_mutex);
        set_english(context);
        if (!decoder || !fuxi_decode_at(decoder.get(), input.c_str(), 0, scheme, position)) return payload.c_str();
        try {
            boost::property_tree::ptree result;
            std::istringstream data(fuxi_result(decoder.get()));
            boost::property_tree::read_json(data, result);
            for (const auto& entry : result.get_child("at")) {
                AtItem item;
                item.begin = entry.second.get<size_t>("begin");
                item.end = entry.second.get<size_t>("end");
                item.scheme = entry.second.get<std::string>("scheme");
                item.code = input.substr(item.begin, item.end - item.begin);
                item.text = entry.second.get<std::string>("text");
                item.full = entry.second.get<std::string>("full");
                item.score = entry.second.get<double>("score");
                items.push_back(std::move(item));
            }
        } catch (const std::exception&) {
            return payload.c_str();
        }
    }
    {
        std::unordered_map<std::string, double> scores;
        const auto state = state_for(context);
        if (state && context->get_option("fuxi_model") && !context->get_option("fuxi_private")) {
            std::lock_guard<std::mutex> lock(state->mutex);
            scores = state->scores;
        }
        if (!scores.empty()) {
            std::stable_sort(items.begin(), items.end(), [&scores](const AtItem& a, const AtItem& b) {
                const auto left = scores.find(a.full), right = scores.find(b.full);
                if (left == scores.end() || right == scores.end()) return left != scores.end();
                return a.score + 0.8 * left->second > b.score + 0.8 * right->second;
            });
        }
        for (const auto& item : items) {
            payload += "A\x1f";
            payload += item.scheme;
            payload += '\x1f';
            payload += item.code;
            payload += '\x1f';
            payload += item.text;
            payload += '\x1f';
            payload += item.full;
            payload += '\x1f';
            payload += std::to_string(item.begin);
            payload += '\x1f';
            payload += std::to_string(item.end);
            payload += '\x1f';
            payload += std::to_string(item.score);
            payload += '\x1e';
        }
    }
    return payload.c_str();
}

extern "C" RIME_DLL const char* FuxiRimeWindow(RimeSessionId id, size_t start, size_t stop,
                                               const char* prefix, int rank_active) {
    thread_local std::string payload;
    payload.clear();
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return payload.c_str();
    const auto* context = session->context();
    const auto input = context->input().substr(0, stop);
    if (start >= input.size()) return payload.c_str();
    const char* scheme = context->get_option("fuxi_wubi") ? "wubi86" :
                         context->get_option("fuxi_pinyin") ? "pinyin" :
                         context->get_option("fuxi_english") ? "english" : "";
    try {
        boost::property_tree::ptree decoded;
        {
            std::lock_guard<std::mutex> lock(decoder_mutex);
            const fuxi::PhraseIndex* phrases = nullptr;
#ifdef _WIN32
            if (user_choices && !context->get_option("fuxi_private")) phrases = user_choices->phrases();
#endif
            set_english(context);
            if (!decoder || !fuxi_decode_phrases(decoder.get(), input.c_str(), start, scheme, phrases))
                return payload.c_str();
            std::istringstream data(fuxi_result(decoder.get()));
            boost::property_tree::read_json(data, decoded);
        }
        auto history = prefix ? std::string(prefix) : history_before(context, start);
        // Mode 2 selects the path for the editable gap. Mode 3 projects
        // its final phrase onto the local menu without a second inference.
        std::string preferred;
        if (rank_active == 3) {
            const auto split = history.rfind('\x1f');
            if (split != std::string::npos) {
                preferred = history.substr(split + 1);
                history.resize(split);
            }
        }
        const auto state = state_for(context);
        std::unordered_map<std::string, double> scores;
        const bool model = state && context->get_option("fuxi_model") && !context->get_option("fuxi_private");
        // Mode 4 scores only the suffix after a manual choice. It must not
        // replace the trial or change the ordering of the user's open menu.
        if ((rank_active == 2 || rank_active == 4) && model && decoded.get_child("sentences").size() > 1) {
            SentenceBatch batch(decoded, input);
            const auto key = "sentence:" + history + '\0' + input + '\0' + std::to_string(start) + '\0' + scheme;
            scores = window_scores(state, key, history, batch.texts, batch.records);
            payload += scores.empty() ? "P\x1e" : "R\x1e";
        }
        if (rank_active < 0 && !start && state && context->get_option("fuxi_model") && !context->get_option("fuxi_private")) {
            std::lock_guard<std::mutex> lock(state->mutex);
            if (state->returned == history + '\0' + input + '\0' + scheme) scores = state->scores;
        }
        if (!scores.empty()) SentenceBatch(decoded, input).promote(decoded, scores);
        struct Item {
            RankState::TrialItem trial;
            std::string layout, hint, kind;
            size_t end;
            bool short_wubi;
            std::string features;
            int priority=0;
        };
        std::vector<Item> items;
        for (const auto& entry : decoded.get_child("menu")) {
            const auto& path = entry.second;
            const auto& segments = path.get_child("segments");
            if (segments.empty()) continue;
            const auto& first = segments.front().second;
            const auto end = first.get<size_t>("end");
            Item item{{first.get<std::string>("scheme"), input.substr(start, end - start),
                       first.get<std::string>("text"), {}, path.get<double>("score"), 0.0}, {},
                       first.get<std::string>("hint", ""), first.get<std::string>("type"), end,
                       first.get<std::string>("scheme") == "wubi86" && first.get<std::string>("type") == "short" &&
                           end - start == 2 && first.get_child("chars").size() == 1};
            if(rank_active==1 && model)item.features=path_features(segments,item.trial.decoder);
            for (const auto& part : segments) {
                const auto& segment = part.second;
                const auto begin = segment.get<size_t>("begin");
                const auto stop = segment.get<size_t>("end");
                const auto value = segment.get<std::string>("text");
                item.trial.full += value;
                item.layout += "S\x1f" + segment.get<std::string>("scheme") + '\x1f' +
                    input.substr(begin, stop - begin) + '\x1f' + value + '\x1f' +
                    std::to_string(begin) + '\x1f' + std::to_string(stop) + '\x1e';
                for (const auto& piece : segment.get_child("chars")) {
                    const auto& character = piece.second;
                    item.layout += "T\x1f" + character.get<std::string>("text") + '\x1f' +
                        character.get<std::string>("begin") + '\x1f' + character.get<std::string>("end") + '\x1e';
                }
            }
            if (const auto score = scores.find(item.trial.full); score != scores.end()) item.trial.model = score->second;
            const bool duplicate = std::any_of(items.begin(), items.end(), [&](const Item& other) {
                return other.end == item.end && other.trial.scheme == item.trial.scheme && other.trial.text == item.trial.text;
            });
            if (!duplicate) items.push_back(std::move(item));
        }
#ifdef _WIN32
        if (!context->get_option("fuxi_private")) {
            std::lock_guard<std::mutex> lock(decoder_mutex);
            if (user_choices) {
                for (auto& item : items) {
                    auto& row = item.trial;
                    if (row.scheme != "raw" && row.scheme != "literal") {
                        const auto boost = user_choices->score(row.scheme, row.code, row.text);
                        // Frequency for a stand-alone shortcut should not
                        // split off the start of an otherwise complete word.
                        row.decoder += item.end == input.size() ? boost : std::min(0.25, boost);
                    }
                }
            }
        }
#endif
        const auto completions = std::stable_partition(items.begin(), items.end(), [](const Item& item) {
            return item.hint.empty();
        });
        std::stable_sort(items.begin(), completions, [](const Item& a, const Item& b) {
            return a.trial.decoder > b.trial.decoder;
        });
        if (rank_active == 1 && model) {
            std::vector<std::string> paths, records;
            for (auto it = items.begin(); it != completions && paths.size() < 8; ++it) {
                const auto& row = it->trial;
                if (row.scheme == "raw" || row.scheme == "literal" ||
                    std::find(paths.begin(), paths.end(), row.full) != paths.end()) continue;
                paths.push_back(row.full);
                records.push_back(row.scheme + '\t' + it->kind + '\t' + std::to_string(row.code.size()) + '\t' + row.code + '\t' + row.text + it->features);
            }
            const auto key = history + '\0' + input + '\0' + std::to_string(start) + '\0' + scheme;
            scores = window_scores(state, key, history, paths, records);
        }
        if (!scores.empty()) {
            for (auto& item : items) {
                const auto match = scores.find(item.trial.full);
                if (match != scores.end()) item.trial.model = match->second;
            }
            std::stable_sort(items.begin(), completions, [&scores](const Item& left, const Item& right) {
                const bool a = scores.count(left.trial.full) != 0, b = scores.count(right.trial.full) != 0;
                if (a != b) return a;
                return left.trial.decoder + 0.8 * left.trial.model > right.trial.decoder + 0.8 * right.trial.model;
            });
        }
        if (completions != items.begin() && completions != items.end()) {
            std::rotate(items.begin() + 1, completions, items.end());
        }
        if (scheme[0] == '\0' || std::string_view(scheme) == "wubi86") {
            const auto exact = std::find_if(items.begin(), items.end(), [](const Item& item) {
                return item.short_wubi && item.hint.empty();
            });
            const bool paired = !items.empty() && items.front().trial.scheme == "wubi86" &&
                                !items.front().short_wubi && items.front().end == input.size();
            const auto visible = items.begin() + (input.size() - start == 2 && !paired ? 0 : std::min<size_t>(2, items.size()));
            if (exact != items.end() && exact > visible) std::rotate(visible, exact, exact + 1);
        }
        if (!preferred.empty() && model) {
            auto match = std::find_if(items.begin(), items.end(), [&](const Item& item) {
                return item.trial.full == preferred && item.hint.empty();
            });
            if (match != items.end()) std::rotate(items.begin(), match, match + 1);
        }
        // A newly coined word should be reachable immediately, including
        // after model reranking. An explicit saved correction below still wins.
        if (items.size()>1) {
            const auto word = std::find_if(items.begin(),items.end(),[&](const Item& item) {
                return item.kind=="learned" && item.end==input.size();
            });
            if (word != items.end()) {
                const auto target = items.begin() + (word->trial.text==items.front().trial.full ? 0 : 1);
                if (word>target) std::rotate(target,word,word+1);
            }
        }
#ifdef _WIN32
        // A deliberate correction applies to this exact input, never to a
        // prefix of a longer word. Keep it in front even after late scores.
        if (!context->get_option("fuxi_private")) {
            std::lock_guard<std::mutex> lock(decoder_mutex);
            if (user_choices) {
                const auto saved = std::find_if(items.begin(), items.end(), [&](const Item& item) {
                    const auto& row = item.trial;
                    return item.end == input.size() && user_choices->correction(row.scheme, row.code, row.text, false);
                });
                if (saved != items.end()) std::rotate(items.begin(), saved, saved + 1);
                for(auto& i:items) i.priority=user_choices->priority(i.trial.scheme,i.trial.code,i.trial.text);
                std::stable_sort(items.begin(),items.end(),[](const Item& a,const Item& b){return a.priority>b.priority;});
            }
        }
#endif
        if (state && rank_active != 0 && rank_active != 4) {
            std::lock_guard<std::mutex> lock(state->mutex);
            if (rank_active > 0 && model) {
                auto& order = rank_active == 2 ? state->sentence_order : state->local_order;
                const auto key = input + '\0' + scheme + '\0' + std::to_string(start) + '\0' + history;
                auto identity = [](const Item& item) {
                    const auto& r = item.trial;
                    return r.scheme + '\t' + r.code + '\t' + r.text;
                };
                if (order.key == key && !scores.empty() && items.size() > 1) {
                    // A new winner may move to row 1. All other rows keep
                    // their relative positions, including manual completions.
                    auto position = [&](const Item& item) {
                        return std::find(order.rows.begin(), order.rows.end(), identity(item));
                    };
                    std::stable_sort(items.begin()+1, items.end(), [&](const Item& a, const Item& b) {
                        return position(a) < position(b);
                    });
                } else {
                    order.key = key;
                    order.rows.clear();
                    for (const auto& item : items) order.rows.push_back(identity(item));
                }
            }
            state->trial_items.clear();
            state->trial_input = input;
            state->trial_context = history;
            state->trial_scheme = scheme;
            for (const auto& item : items) state->trial_items.push_back(item.trial);
        }
        for (const auto& item : items) {
            const auto& row = item.trial;
            payload += "A\x1f" + row.scheme + '\x1f' + row.code + '\x1f' + row.text + '\x1f' + row.full +
                '\x1f' + (item.hint.empty() ? row.code : item.hint) + '\x1e';
            payload += item.layout;
        }
    } catch (const std::exception&) {
        payload.clear();
    }
    return payload.c_str();
}

extern "C" RIME_DLL const char* FuxiRimeFrom(RimeSessionId id, size_t start) {
    return FuxiRimeWindow(id, start, std::string::npos, nullptr, -1);
}

extern "C" RIME_DLL int FuxiRimeSaveSentence(RimeSessionId id,const char* code,const char* text,int previous) {
#ifdef _WIN32
    try {
        auto session=rime::Service::instance().GetSession(id);
        if (!session || !code || !text || session->context()->get_option("fuxi_private")) return 0;
        std::lock_guard<std::mutex> lock(decoder_mutex);
        return user_choices ? user_choices->save_sentence(code,text,previous) : 0;
    } catch (const std::exception&) { return 0; }
#else
    return 0;
#endif
}

extern "C" RIME_DLL int FuxiRimeLearnPhrases(RimeSessionId id, const char* rows, size_t previous,
                                            int active_ms, int edits) {
#ifdef _WIN32
    try {
        const auto session = rime::Service::instance().GetSession(id);
        if (!session || !rows || previous > 3 || session->context()->get_option("fuxi_private")) return 0;
        std::lock_guard<std::mutex> lock(decoder_mutex);
        return user_choices && user_choices->record_phrases(rows, previous, active_ms, edits);
    } catch (const std::exception&) { return 0; }
#else
    return 0;
#endif
}

extern "C" RIME_DLL int FuxiRimeLearn(RimeSessionId id, const char* scheme, const char* code, const char* text) {
    // Records an explicit choice made in the candidate window, including choices
    // committed without going through Rime's own commit path.
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return 0;
    const auto* context = session->context();
    if (context->get_option("fuxi_private")) return 0;
    const auto state = state_for(context);
    if (!state) return 0;
    const std::string selected = scheme ? scheme : "";
    const std::string typed = code ? code : "";
    const std::string output = text ? text : "";
    if (selected.empty() || typed.empty() || output.empty()) return 0;
    if (selected == "raw" || selected == "literal") return 0;
    {
        std::lock_guard<std::mutex> lock(state->mutex);
        state->returned.clear();
        state->trailing_returned.clear();
    }
#ifdef _WIN32
    {
        std::lock_guard<std::mutex> lock(decoder_mutex);
        if (user_choices && user_choices->record(selected, typed, output)) return 1;
    }
#endif
    const std::string record = selected + '\t' + "full" + '\t' +
        std::to_string(typed.size()) + '\t' + typed + '\t' + output;
    auto request = std::make_unique<Request>();
    request->state = state;
    request->learning = true;
    request->payload = "\x01" "fuxi-learn";
    request->payload += '\0' + record;
    return send_request(std::move(request)) ? 1 : 0;
}

// TSF stores the choice once through FuxiRimeLearn, even offline. Send only
// the comparison to the online ranker when the user overrides the default.
extern "C" RIME_DLL int FuxiRimeContrast(RimeSessionId id, const char* pair) {
    const auto session = rime::Service::instance().GetSession(id);
    if (!session || session->context()->get_option("fuxi_private") || !pair || !*pair) return 0;
    const std::string record(pair);
    const auto split = record.find('\x1f');
    if (split == std::string::npos || record.substr(0, split) == record.substr(split + 1)) return 0;
    std::istringstream input(record.substr(0, split));
    std::string scheme, kind, span, code, text;
    if (!std::getline(input, scheme, '\t') || !std::getline(input, kind, '\t') ||
        !std::getline(input, span, '\t') || !std::getline(input, code, '\t') || !std::getline(input, text) ||
        scheme == "raw" || scheme == "literal" || code.empty() || text.empty()) return 0;
    bool saved = false;
    {
        std::lock_guard<std::mutex> lock(decoder_mutex);
        if (user_choices) saved = user_choices->correction(scheme, code, text, true);
    }
    auto request = std::make_unique<Request>();
    request->learning = true;
    request->payload = "\x03" "fuxi-contrast";
    request->payload += '\0';
    request->payload += pair;
    return send_request(std::move(request)) || saved ? 1 : 0;
}

extern "C" RIME_DLL int FuxiRimeRecordTrial(RimeSessionId id, int chosen, const char* committed) {
    // Stores one complete decision: context, code, candidate set and the choice.
    // Later on this is the training and evaluation corpus for the ranker.
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return 0;
    const auto* context = session->context();
    if (context->get_option("fuxi_private")) return 0;
    const auto state = state_for(context);
    if (!state) return 0;
    std::vector<RankState::TrialItem> items;
    std::string input, history, scheme;
    {
        std::lock_guard<std::mutex> lock(state->mutex);
        if (state->trial_items.empty()) return 0;
        items = state->trial_items;
        input = state->trial_input;
        history = state->trial_context;
        scheme = state->trial_scheme;
    }
    boost::property_tree::ptree root;
    root.put("input", input);
    root.put("scheme", scheme);
    root.put("context", history);
    root.put("committed", committed ? committed : "");
    root.put("chosen", chosen);
    boost::property_tree::ptree candidates;
    for (const auto& item : items) {
        boost::property_tree::ptree entry;
        entry.put("text", item.text);
        entry.put("full", item.full);
        entry.put("scheme", item.scheme);
        entry.put("code", item.code);
        entry.put("decoder", item.decoder);
        entry.put("model", item.model);
        candidates.push_back({"", entry});
    }
    root.add_child("candidates", candidates);
    std::ostringstream json;
    boost::property_tree::write_json(json, root, false);
    auto request = std::make_unique<Request>();
    request->state = state;
    request->learning = true;
    request->payload = "\x02" "fuxi-trial";
    request->payload += '\0' + json.str();
    return send_request(std::move(request)) ? 1 : 0;
}

extern "C" RIME_DLL int FuxiRimeAnchor(RimeSessionId id) {
    // Freezes everything up to the end of the current phrase: the caret moves there
    // and only the remaining input is decoded again.
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return 0;
    auto* context = session->context();
    if (context->composition().empty()) return 0;
    const auto& last = context->composition().back();
    if (last.end <= last.start) return 0;
    context->set_caret_pos(last.end);
    return context->RefreshNonConfirmedComposition();
}

extern "C" RIME_DLL int FuxiRimeTrimAt(RimeSessionId id, size_t position) {
    // Drops every phrase starting at or after position, which undoes the automatic
    // decoding from there while keeping confirmed text in front.
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return 0;
    auto* context = session->context();
    if (context->composition().empty() || position > context->input().size()) return 0;
    auto& composition = context->composition();
    while (!composition.empty() && composition.back().start >= position) composition.pop_back();
    context->set_caret_pos(position);
    return context->RefreshNonConfirmedComposition();
}

extern "C" RIME_DLL int FuxiRimeCommitAll(RimeSessionId id) {
    const auto session = rime::Service::instance().GetSession(id);
    if (!session) return 0;
    auto* context = session->context();
    const auto current = std::dynamic_pointer_cast<PhraseCandidate>(context->GetSelectedCandidate());
    if (current && !context->composition().empty()) {
        auto& active = context->composition().back();
        // Commit the same full path displayed by Fuxi, preserving earlier confirmed segments.
        active.end = context->input().size();
        active.selected_index = 0;
        active.menu = rime::New<rime::Menu>();
        auto output = rime::New<rime::FifoTranslation>();
        output->Append(rime::New<rime::SimpleCandidate>("fuxi", active.start, active.end, current->full));
        active.menu->AddTranslation(output);
    }
    return session->CommitComposition();
}
