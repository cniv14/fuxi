#include <jni.h>
#include <rime_api.h>
#include <mutex>
#include <string>
#include <stdexcept>

#include "translator.h"
namespace fx {
std::mutex gate;
RimeApi* api = nullptr;
RimeSessionId session = 0;
std::string current;

std::string utf(JNIEnv* env, jstring value) {
    const auto* ptr = env->GetStringUTFChars(value, nullptr);
    if (!ptr) throw std::runtime_error("Invalid UTF-8");
    std::string result(ptr);
    env->ReleaseStringUTFChars(value, ptr);
    return result;
}

void closeSession() {
    if (session) api->destroy_session(session);
    session = 0;
    current.clear();
    if (api) api->finalize();
    api = nullptr;
}

void activate(const std::string &root, const std::string &schema, bool deploy) {
    if (!deploy && session && current == root + "/" + schema) return;
    closeSession();
    api = rime_get_api();
    RIME_STRUCT(RimeTraits, traits);
    const std::string source = root + "/source";
    const std::string user = root + "/user";
    traits.shared_data_dir = source.c_str();
    traits.user_data_dir = user.c_str();
    traits.distribution_name = "Fuxi";
    traits.distribution_code_name = "fuxi";
    traits.distribution_version = "0.2";
    // Deliberately omit extension modules: imported packages are data, never scripts.
    static const char* modules[] = {"default", "deployer", nullptr};
    traits.modules = modules;
    api->setup(&traits);
    api->initialize(&traits);
    registerTranslator();
    if (deploy) {
        if (!api->deploy_config_file("default.yaml", "config_version") ||
            !api->deploy_schema((source + "/" + schema + ".schema.yaml").c_str()))
            throw std::runtime_error("Rime failed to deploy schema or dictionary");
    }
    session = api->create_session();
    if (!session || !api->select_schema(session, schema.c_str()))
        throw std::runtime_error("Rime could not activate schema");
    api->set_option(session, "ascii_mode", False);
    api->set_option(session, "incognito", True);
    current = root + "/" + schema;
}
}

// Always reconstruct input from the caller's snapshot. A cancelled suggestion request
// cannot leave residual keystrokes in the next editor or the next Rime schema.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_fuxi_input_fuxi_NativeRime_run(JNIEnv* env, jobject, jstring root, jstring id,
                                    jstring input, jboolean deploy) {
    using namespace fx;
    std::lock_guard<std::mutex> guard(gate);
    try {
        const auto dir = utf(env, root);
        if (dir.empty()) { closeSession(); return nullptr; }
        activate(dir, utf(env, id), deploy);
        std::string result;
        if (!deploy) {
            const auto code = utf(env, input);
            api->clear_composition(session);
            api->set_input(session, code.c_str());
            api->set_caret_pos(session, code.size());
            RimeCandidateListIterator it{};
            if (api->candidate_list_begin(session, &it)) {
                for (int i = 0; i < 60 && api->candidate_list_next(&it); ++i) {
                    if (!it.candidate.text) continue;
                    // The pinned librime iterator owns a Menu pointer. Preserve how
                    // much of the code a phrase consumes, including partial matches.
                    auto cand = static_cast<rime::Menu*>(it.ptr)->GetCandidateAt(it.index);
                    if (!cand || !cand->end() || cand->end() > code.size()) continue;
                    result.append(std::to_string(cand->end()));
                    result.push_back(':');
                    result.append(it.candidate.text);
                    result.push_back('\0');
                }
                api->candidate_list_end(&it);
            }
            api->clear_composition(session);
        }
        auto data = env->NewByteArray(result.size());
        if (data && !result.empty())
            env->SetByteArrayRegion(data, 0, result.size(), reinterpret_cast<const jbyte*>(result.data()));
        return data;
    } catch (const std::exception &e) {
        closeSession();
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
        return nullptr;
    }
}
