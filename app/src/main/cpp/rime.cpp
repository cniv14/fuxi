#include <jni.h>
#include <rime_api.h>
#include <mutex>
#include <sstream>
#include <string>
#include <stdexcept>

#include "translator.h"
namespace fx {
std::mutex gate;
RimeApi* api = nullptr;
RimeSessionId session = 0;
std::string current;
jlong live_owner=0;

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
    live_owner=0;
    if (api) api->finalize();
    api = nullptr;
}

void activate(const std::string &root, const std::string &schema, bool deploy, bool standalone, bool lua) {
    static bool was_standalone=false, was_lua=false;
    if (!deploy && session && lua==was_lua && standalone==was_standalone && current == root + "/" + schema) return;
    was_standalone=standalone; was_lua=lua;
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
    // Lua is enabled only in an explicitly trusted standalone session.
    static const char* modules[] = {"default", "deployer",
#ifdef __ANDROID__
        "grammar",
#endif
        nullptr};
    traits.modules = modules;
#ifdef __ANDROID__
    static const char* scripted[]={"default","deployer","grammar","lua",nullptr};
    if(standalone && lua)traits.modules=scripted;
#endif
    api->setup(&traits);
    api->initialize(&traits);
    if (!standalone) registerTranslator();
    if (deploy) {
        if (!api->deploy_config_file("default.yaml", "config_version") ||
            !api->deploy_schema((source + "/" + schema + ".schema.yaml").c_str()))
            throw std::runtime_error("Rime failed to deploy schema or dictionary");
    }
    session = api->create_session();
    if (!session || !api->select_schema(session, schema.c_str()))
        throw std::runtime_error("Rime could not activate schema");
    if (!standalone) api->set_option(session, "ascii_mode", False);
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
        live_owner=0;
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

// Native sessions are sequential: do not reconstruct the composition between
// keystrokes. The session owner changes on editor switch, reset and redeploy.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_fuxi_input_fuxi_NativeRime_step(JNIEnv* env,jobject,jstring root,jstring id,
        jlong owner,jint command,jboolean private_input,jint mask,jstring initial) {
    using namespace fx;
    std::lock_guard<std::mutex> guard(gate);
    try {
        const auto dir=utf(env,root), schema=utf(env,id);
        activate(dir,schema,false,true,!private_input && utf(env,initial).find("@trusted_lua ")==0);
        if (live_owner!=owner) {
            // A different input field must not inherit commit history, transient
            // options or context-sensitive learning from the previous editor.
            if (live_owner) {
                api->destroy_session(session);
                session=api->create_session();
                if (!session || !api->select_schema(session,schema.c_str()))
                    throw std::runtime_error("Rime could not reset editor session");

            }
            api->clear_composition(session);
            std::istringstream options(utf(env,initial));
            std::string option;
            while (options >> option) {
                if (option=="@trusted_lua" || option.size()<2 || option.size()>90 || option[1]=='_' || option.substr(1)=="incognito") continue;
                api->set_option(session,option.c_str()+1,option[0]=='+');
            }
            live_owner=owner;
        }
        if (api->get_option(session,"incognito")!=private_input) api->set_option(session,"incognito",private_input);
        bool handled=false;
        if (command>=0x40000) {
            const char* text=api->get_input(session);
            if (text && size_t(command-0x40000)<=std::string(text).size()) {
                api->set_caret_pos(session,command-0x40000);
                handled=true;
            }
        } else if (command>=0x30000) handled=api->highlight_candidate_on_current_page(session,command-0x30000);
        else if (command>=0x20000) handled=!private_input && api->delete_candidate_on_current_page(session,command-0x20000);
        else if (command>=0x10000) handled=api->select_candidate_on_current_page(session,command-0x10000);
        else if (command==-1) handled=api->commit_composition(session);
        else if (command==-2) { api->clear_composition(session); handled=true; }
        else if (command==-3 || command==-4) handled=api->change_page(session,command==-4);
        else if (command==-5) {
            api->set_option(session,"ascii_mode",!api->get_option(session,"ascii_mode"));
            handled=true;
        } else if (command==-6) handled=true;
        else handled=api->process_key(session,command,mask);

        std::string out;
        auto append=[&](const char* value) {
            if (value) out.append(value);
            out.push_back('\0');
        };
        append(handled ? "1":"0");
        RIME_STRUCT(RimeCommit, commit);
        if (api->get_commit(session,&commit)) {
            append(commit.text);
            api->free_commit(&commit);
        } else append(nullptr);
        append(api->get_input(session));
        RIME_STRUCT(RimeContext, ctx);
        if (!api->get_context(session,&ctx)) throw std::runtime_error("Rime session unavailable");
        append(ctx.composition.preedit);
        append(ctx.commit_text_preview);
        auto number=[&](int value) { append(std::to_string(value).c_str()); };
        number(ctx.menu.highlighted_candidate_index);
        number(ctx.menu.page_no);
        number(ctx.menu.is_last_page || ctx.menu.num_candidates==0);
        number(ctx.composition.cursor_pos);
        number(api->get_caret_pos(session));
        number(api->get_option(session,"ascii_mode"));
        for (int i=0;i<ctx.menu.num_candidates;++i) {
            append(ctx.menu.candidates[i].text);
            append(ctx.menu.candidates[i].comment);
            if (ctx.select_labels && ctx.select_labels[i]) append(ctx.select_labels[i]);
            else if (ctx.menu.select_keys && i<int(std::string(ctx.menu.select_keys).size()))
                append(std::string(1,ctx.menu.select_keys[i]).c_str());
            else number((i+1)%10);
        }
        api->free_context(&ctx);
        auto data=env->NewByteArray(out.size());
        if (data) env->SetByteArrayRegion(data,0,out.size(),reinterpret_cast<const jbyte*>(out.data()));
        return data;
    } catch(const std::exception& e) {
        closeSession();
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());
        return nullptr;
    }
}
