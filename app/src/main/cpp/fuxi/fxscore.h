#pragma once
#include <cstdint>
#include <atomic>
#include <chrono>
#include <string>
#include <vector>

namespace fxlang {
using Tokens = std::vector<int>;
struct SearchControl {
    using Clock=std::chrono::steady_clock;
    const std::atomic<int64_t>* latest=nullptr;
    int64_t ticket=0;
    Clock::time_point deadline=Clock::time_point::max();
    bool stale()const{return latest && latest->load(std::memory_order_relaxed)!=ticket;}
    bool stop()const{return stale() || Clock::now()>=deadline;}
};
bool tryPrefill(intptr_t model,const std::vector<Tokens>& prefixes,const SearchControl& control);
int missingRows(intptr_t model,const std::vector<Tokens>& prefixes);
void prefill(intptr_t model,const std::vector<Tokens>& prefixes);
Tokens edgeTokens(intptr_t model,const std::string& text);
Tokens tokenize(intptr_t model, const std::string& text);
const std::vector<float>& distribution(intptr_t model, const Tokens& text, bool& hit);
void clearSearch(intptr_t model);
}
