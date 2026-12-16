#include <jni.h>
#include <mutex>

// The upstream Engine has internal linkage. Keep it private to this library.
#include "core.cpp"
#include "../translator.h"

namespace {
std::unique_ptr<Engine> decoder;
std::string builtin;
const char *exclusive = "";
bool queried = false;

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
    JNIEnv *env, jobject, jstring input, jint mode, jint mask, jint englishCase, jstring alternatives) {
    static const char *const schemes[] = {"", "wubi86", "pinyin", "english", "natural"};
    std::lock_guard<std::mutex> guard(fx::gate);
    if (!decoder || mode < 0 || mode >= 5) return nullptr;
    const char *raw = env->GetStringUTFChars(input, nullptr);
    if (!raw) return nullptr;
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
