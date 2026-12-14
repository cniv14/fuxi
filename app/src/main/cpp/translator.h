#pragma once
#include <rime/translator.h>
#include <rime/segmentation.h>
#include <rime/translation.h>
#include <rime/menu.h>
#include <mutex>
namespace fx {
extern std::mutex gate;
void activate(const std::string&, const std::string&, bool);
extern RimeApi* api;
extern RimeSessionId session;
void registerTranslator();
}
