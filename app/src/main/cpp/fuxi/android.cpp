#include <jni.h>
#include <mutex>

// The upstream Engine has internal linkage. Keep it private to this library.
#include "core.cpp"

namespace {
std::unique_ptr<Engine> decoder;
std::mutex lock;

void loadTable(JNIEnv *env, Engine &engine, const char *scheme, jbyteArray bytes) {
    std::string data(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, data.size(), reinterpret_cast<jbyte *>(data.data()));
    std::istringstream stream(data);
    engine.load(scheme, stream);
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_fcitx_fcitx5_android_input_fuxi_FuxiEngine_initialize(
    JNIEnv *env, jobject, jbyteArray wubi, jobject pinyin, jbyteArray english) {
    std::lock_guard<std::mutex> guard(lock);
    if (decoder) return JNI_TRUE;
    try {
        auto engine = std::make_unique<Engine>();
        loadTable(env, *engine, "wubi86", wubi);
        engine->frost.emplace(static_cast<const char *>(env->GetDirectBufferAddress(pinyin)),
                              env->GetDirectBufferCapacity(pinyin));
        engine->build_prior();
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
Java_org_fcitx_fcitx5_android_input_fuxi_FuxiEngine_decode(
    JNIEnv *env, jobject, jstring input, jint mode) {
    static const char *const schemes[] = {"", "wubi86", "pinyin", "english"};
    std::lock_guard<std::mutex> guard(lock);
    if (!decoder || mode < 0 || mode >= 4) return nullptr;
    const char *raw = env->GetStringUTFChars(input, nullptr);
    if (!raw) return nullptr;
    const bool ok = fuxi_decode_menu(decoder.get(), raw, 0, schemes[mode]);
    env->ReleaseStringUTFChars(input, raw);
    if (!ok) return nullptr;
    // Dictionary text can include supplementary Han characters. Return real UTF-8.
    const auto &json = decoder->result;
    auto bytes = env->NewByteArray(json.size());
    if (bytes) env->SetByteArrayRegion(bytes, 0, json.size(),
                                       reinterpret_cast<const jbyte *>(json.data()));
    return bytes;
}
