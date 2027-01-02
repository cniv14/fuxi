#include <jni.h>
#include <mutex>

// The upstream Engine has internal linkage. Keep it private to this library.
#define FX_CAPTURE_GRAPH
#include "core.cpp"
#include "guided.h"
#include "../translator.h"

namespace {
std::unique_ptr<Engine> decoder;
std::string builtin;
const char *exclusive = "";
bool queried = false;
jlong graphTicket=0;
std::atomic<int64_t> latestCapture{0};
std::string graphCode;

// Port of the Windows fork's ParallelTranslator. The same query produces
// both native Rime candidates and the richer segmented Android preview.
class ParallelTranslator final : public rime::Translator {
public:
    using Translator::Translator;
    rime::an<rime::Translation> Query(const std::string& input, const rime::Segment& segment) override {
        if (!decoder || !fuxi_decode_menu(decoder.get(), input.c_str(), 0, exclusive)) return nullptr;
        queried = true;
        auto out = rime::New<rime::FifoTranslation>();
        for (const auto& item : decoder->suggestions) {
            out->Append(rime::New<rime::SimpleCandidate>("fuxi", segment.start,
                segment.start + item.end, item.text, item.scheme, input.substr(0, item.end)));
        }
        return out;
    }
};

void loadTable(JNIEnv *env, Engine &engine, const char *scheme, jbyteArray bytes) {
    std::string data(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, data.size(), reinterpret_cast<jbyte *>(data.data()));
    std::istringstream stream(data);
    engine.load(scheme, stream);
}
}

void fx::registerTranslator() {
    rime::Registry::instance().Register("fuxi_parallel_translator", new rime::Component<ParallelTranslator>);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_cn_fuxi_input_fuxi_FuxiEngine_initialize(
    JNIEnv *env, jobject, jbyteArray wubi, jobject pinyin, jobject natural, jbyteArray english, jstring root, jbyteArray extraPinyin, jbyteArray extraNatural) {
    std::lock_guard<std::mutex> guard(fx::gate);
    if (decoder) return JNI_TRUE;
    try {
        const char* dir = env->GetStringUTFChars(root, nullptr);
        if (!dir) return JNI_FALSE;
        builtin = dir;
        env->ReleaseStringUTFChars(root, dir);
        fx::activate(builtin, "fuxi", true);
        auto engine = std::make_unique<Engine>();
        loadTable(env, *engine, "wubi86", wubi);
        engine->frost.emplace(static_cast<const char *>(env->GetDirectBufferAddress(pinyin)),
                              env->GetDirectBufferCapacity(pinyin));
        engine->natural.emplace(static_cast<const char *>(env->GetDirectBufferAddress(natural)),
                                env->GetDirectBufferCapacity(natural), &engine->frost.value());
        loadTable(env,*engine,"pinyin",extraPinyin);
        loadTable(env,*engine,"natural",extraNatural);
        loadTable(env, *engine, "english", english);
        engine->english_case = 4; // Preserve the case of typed English.
        decoder = std::move(engine);
        return JNI_TRUE;
    } catch (const std::exception &e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_fuxi_input_fuxi_FuxiEngine_decode(
    JNIEnv *env, jobject, jstring input, jint mode, jint mask, jint englishCase, jstring alternatives, jlong capture) {
    static const char *const schemes[] = {"", "wubi86", "pinyin", "english", "natural"};
    std::lock_guard<std::mutex> guard(fx::gate);
    if (!decoder || mode < 0 || mode >= 5) return nullptr;
    const char *raw = env->GetStringUTFChars(input, nullptr);
    if (!raw) return nullptr;
    latestCapture.store(capture,std::memory_order_relaxed);
    decoder->capture=capture!=0;
    if(capture){
        decoder->captured.clear();
        graphTicket=capture;
        graphCode=raw;
    }
    decoder->mixed_mask = mask;
    decoder->english_case = englishCase;
    try {
        fx::activate(builtin, "fuxi", false);
        decoder->groups.clear();
        if (alternatives) {
            std::istringstream keys(fx::utf(env,alternatives));
            std::string key;
            while(keys >> key) decoder->groups.push_back(key);
        }
        exclusive = schemes[mode];
        fx::api->clear_composition(fx::session);
        queried = false;
        fx::api->set_input(fx::session, raw);
        fx::api->set_caret_pos(fx::session, std::strlen(raw));
    } catch (const std::exception& e) {
        env->ReleaseStringUTFChars(input, raw);
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
        return nullptr;
    }
    env->ReleaseStringUTFChars(input, raw);
    if (!queried) return nullptr;
    // Dictionary text can include supplementary Han characters. Return real UTF-8.
    const auto &json = decoder->result;
    auto bytes = env->NewByteArray(json.size());
    if (bytes) env->SetByteArrayRegion(bytes, 0, json.size(),
                                       reinterpret_cast<const jbyte *>(json.data()));
    return bytes;
}

// Bounded exact dictionary probes. Do not change the active Rime session,
// decoder input, or ranking of the original spelling.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_fuxi_input_fuxi_FuxiEngine_probe(JNIEnv *env,jobject,jstring spellings,jint mask) {
    std::lock_guard<std::mutex> guard(fx::gate);
    if(!decoder) return nullptr;
    try {
        std::istringstream input(fx::utf(env,spellings));
        std::vector<Edge> hits;
        std::string code;
        for(int rank=0; rank<128 && input>>code; ++rank) {
            if(code.empty() || code.size()>24) continue;
            const auto begin=hits.size();
            auto exact=[&](const Frost& table,const char* scheme) {
                size_t lo=0,hi=table.count;
                while(lo<hi) {
                    size_t mid=lo+(hi-lo)/2;
                    if(table.at(mid).key<code) lo=mid+1; else hi=mid;
                }
                for(size_t i=lo;i<table.count && i<lo+4;++i) {
                    auto row=table.at(i);
                    if(row.key!=code) break;
                    if(!row.correction) hits.push_back({0,code.size(),std::string(row.text),scheme,"full",row.score,code});
                }
            };
            if((mask&2) && decoder->frost) exact(*decoder->frost,"pinyin");
            if((mask&8) && decoder->natural) exact(*decoder->natural,"natural");
            for(const auto& dict:decoder->dictionaries) {
                const int bit=dict.id=="wubi86"?1:dict.id=="pinyin"?2:dict.id=="natural"?8:4;
                if(!(mask&bit)) continue;
                uint32_t node=0;
                for(char c:code) {
                    const auto& links=dict.trie[node].children;
                    auto it=std::lower_bound(links.begin(),links.end(),c,[](const auto& v,char k){return v.first<k;});
                    if(it==links.end() || it->first!=c) { node=0; break; }
                    node=it->second;
                }
                if(!node) continue;
                const auto& entries=dict.trie[node].entries;
                for(size_t i=0;i<entries.size() && i<4;++i) {
                    const auto& e=entries[i];
                    hits.push_back({0,code.size(),e.text,dict.id,e.type,e.score,code});
                }
            }
            for(size_t i=begin;i<hits.size();++i) hits[i].score-=.32*std::log1p(rank);
        }
        std::stable_sort(hits.begin(),hits.end(),[](const Edge& a,const Edge& b){return a.score>b.score;});
        std::ostringstream out;
        out<<"[";
        std::unordered_set<std::string> seen;
        for(const auto& hit:hits) {
            if(!seen.insert(hit.text).second) continue;
            if(seen.size()>1) out<<",";
            out<<"["<<quote(hit.text)<<","<<quote(hit.hint)<<","<<quote(hit.scheme)<<"]";
            if(seen.size()==16) break;
        }
        out<<"]";
        const auto data=out.str();
        auto bytes=env->NewByteArray(data.size());
        if(bytes) env->SetByteArrayRegion(bytes,0,data.size(),reinterpret_cast<const jbyte*>(data.data()));
        return bytes;
    } catch(const std::exception&) { return nullptr; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_fuxi_input_fuxi_OfflineLM_searchNative(JNIEnv* env,jobject,jlong handle,jlong ticket,
        jstring input,jbyteArray context,jobjectArray personal,jlong session){
    try {
        if(!handle || !ticket)return nullptr;
        const std::string raw=fx::utf(env,input);
        Lattice graph;
        {
            std::lock_guard<std::mutex> guard(fx::gate);
            if(!decoder || ticket!=graphTicket || raw!=graphCode)return nullptr;
            graph.swap(decoder->captured);
            graphTicket=0;
        }
        if(graph.empty())return nullptr;
        static jlong lastSession=0;
        if(session!=lastSession){fxlang::clearSearch(handle);lastSession=session;}
        std::string left(env->GetArrayLength(context),'\0');
        env->GetByteArrayRegion(context,0,left.size(),reinterpret_cast<jbyte*>(left.data()));
        std::vector<Preference> prefs;
        for(int i=0;i<env->GetArrayLength(personal)&&i<120;++i){
            auto line=static_cast<jstring>(env->GetObjectArrayElement(personal,i));
            std::istringstream in(fx::utf(env,line));
            env->DeleteLocalRef(line);
            Preference item;
            if(in>>item.scheme>>item.code>>item.text>>item.frequency>>item.custom)prefs.push_back(item);
        }
        SearchStats stats;
        fxlang::SearchControl control{&latestCapture,ticket};
        auto paths=guidedSearch(graph,raw,handle,left,prefs,stats,95,384,control);
        if(control.stale() || paths.empty())return nullptr;
        auto json=guidedJson(paths);
        auto bytes=env->NewByteArray(json.size());
        if(bytes)env->SetByteArrayRegion(bytes,0,json.size(),reinterpret_cast<const jbyte*>(json.data()));
        return bytes;
    }catch(...){return nullptr;}
}
