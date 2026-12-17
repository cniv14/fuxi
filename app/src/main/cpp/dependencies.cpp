#include <jni.h>
#include <yaml-cpp/yaml.h>
#include <stdexcept>
#include <string>

namespace {
// Parse YAML with the same library as Rime. Only inspect the header of a
// dictionary, never the actual vocabulary. Avoid unbounded alias expansion.
void visit(const YAML::Node& node, const std::string& key, int depth, int& budget,
           std::string& out) {
    if (depth>48 || --budget<0) throw std::runtime_error("YAML too complex");
    if (node.IsMap()) {
        for (const auto& kv : node) {
            if (!kv.first.IsScalar()) continue;
            const auto& name=kv.first.Scalar();
            auto child=name.substr(name.find_last_of('/')+1);
            if ((key=="grammar" && child=="language") || name=="grammar/language") child="grammar/language";
            visit(kv.second,child,depth+1,budget,out);
        }
    } else if (node.IsSequence()) {
        for (const auto& child : node) visit(child,key,depth+1,budget,out);
    } else if (node.IsScalar()) {
        if (key!="dependencies" && key!="import_tables" && key!="dictionary" &&
            key!="opencc_config" && key!="grammar/language" && key!="__include" && key!="__patch" && key!="import_preset") return;
        const auto& value=node.Scalar();
        if (value.empty() || value.size()>512 || value.find_first_of("\r\n\t")!=std::string::npos) return;
        if (out.size()>1024*1024) throw std::runtime_error("Too many YAML references");
        out+=key+"\t"+value+"\n";
    }
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_fuxi_input_fuxi_NativeRime_references(JNIEnv* env,jobject,jbyteArray data) {
    try {
        std::string header(env->GetArrayLength(data),'\0');
        env->GetByteArrayRegion(data,0,header.size(),reinterpret_cast<jbyte*>(header.data()));
        std::string result;
        int limit=100000;
        visit(YAML::Load(header),"",0,limit,result);
        auto bytes=env->NewByteArray(result.size());
        if (bytes && !result.empty()) env->SetByteArrayRegion(bytes,0,result.size(),
            reinterpret_cast<const jbyte*>(result.data()));
        return bytes;
    } catch (const std::exception&) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),"Invalid Rime YAML");
        return nullptr;
    }
}

// A short allow-list, no expression or arbitrary path is evaluated from the UI.
// The original schema stays byte-for-byte intact. Merge into its standard patch.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_fuxi_input_fuxi_NativeRime_settings(JNIEnv* env,jobject,jbyteArray data,jintArray edits) {
    try {
        std::string source(env->GetArrayLength(data),'\0');
        env->GetByteArrayRegion(data,0,source.size(),reinterpret_cast<jbyte*>(source.data()));
        auto root=YAML::Load(source);
        const char* paths[]={"translator/enable_completion","translator/enable_user_dict",
            "translator/enable_sentence","speller/auto_select","speller/max_code_length","menu/page_size"};
        std::string result;
        if (!edits) {
            const YAML::Node& schema=root;
            for (std::string path:paths) {
                auto split=path.find('/');
                const auto section=schema[path.substr(0,split)];
                if (section && section.IsMap()) {
                    auto node=section[path.substr(split+1)];
                    if (node && node.IsScalar()) result+=node.Scalar();
                }
                result+='\n';
            }
            // Preserve the order of both binary and mutually exclusive switches.
            auto switches=schema["switches"];
            if (switches && switches.IsSequence()) for (const auto& item:switches) {
                if (!item.IsMap()) continue;
                auto states=item["states"];
                if (!states || !states.IsSequence() || states.size()<2 || states.size()>32) continue;
                std::string names;
                if (item["name"] && item["name"].IsScalar()) names=item["name"].Scalar();
                else if (auto options=item["options"]; options && options.IsSequence()) {
                    for (const auto& value:options)
                        if (value.IsScalar()) names+=(names.empty() ? "" : " ")+value.Scalar();
                }
                if (names.empty() || names.size()>1024 || names.find_first_of("\r\n\t")!=std::string::npos) continue;
                for (const auto& state:states) {
                    if (!state.IsScalar() || state.Scalar().size()>256 ||
                        state.Scalar().find_first_of("\r\n\t")!=std::string::npos) { names.clear(); break; }
                    names+="\t"+state.Scalar();
                }
                if (!names.empty()) result+=names+"\n";
                if (result.size()>65536) break;
            }
        } else {
            jint values[6];
            if (env->GetArrayLength(edits)!=6) throw std::runtime_error("Invalid patch");
            env->GetIntArrayRegion(edits,0,6,values);
            if (!root.IsNull() && !root.IsMap()) throw std::runtime_error("Invalid custom YAML");
            auto patch=root["patch"];
            if (patch && !patch.IsNull() && !patch.IsMap()) throw std::runtime_error("Expected patch map");
            for (int i=0;i<6;++i) {
                if (values[i]<0) continue;
                if (i<4) root["patch"][paths[i]]=bool(values[i]);
                else if (values[i]<=64 && (i!=5 || (values[i]>=1 && values[i]<=10)))
                    root["patch"][paths[i]]=values[i];
                else throw std::runtime_error("Invalid setting");
            }
            result=YAML::Dump(root)+"\n";
        }
        auto bytes=env->NewByteArray(result.size());
        if (bytes) env->SetByteArrayRegion(bytes,0,result.size(),reinterpret_cast<const jbyte*>(result.data()));
        return bytes;
    } catch(const std::exception&) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),"Invalid Rime settings");
        return nullptr;
    }
}
