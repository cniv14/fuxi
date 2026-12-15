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
            visit(kv.second,name.substr(name.find_last_of('/')+1),depth+1,budget,out);
        }
    } else if (node.IsSequence()) {
        for (const auto& child : node) visit(child,key,depth+1,budget,out);
    } else if (node.IsScalar()) {
        if (key!="dependencies" && key!="import_tables" && key!="dictionary" &&
            key!="__include" && key!="__patch" && key!="import_preset") return;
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
