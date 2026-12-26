#pragma once
#include <rime/translator.h>
#include <rime/segmentation.h>
#include <rime/translation.h>
#include <rime/menu.h>
#include <mutex>
namespace fx {
extern std::mutex gate;
std::string utf(JNIEnv* env,jstring value);
void activate(const std::string&, const std::string&, bool, bool standalone=false, bool lua=false);
extern RimeApi* api;
extern RimeSessionId session;
void registerTranslator();
}
