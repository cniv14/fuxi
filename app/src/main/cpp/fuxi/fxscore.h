#pragma once
#include <cstdint>
#include <string>
#include <vector>

namespace fxlang {
using Tokens = std::vector<int>;
int missingRows(intptr_t model,const std::vector<Tokens>& prefixes);
void prefill(intptr_t model,const std::vector<Tokens>& prefixes);
Tokens edgeTokens(intptr_t model,const std::string& text);
Tokens tokenize(intptr_t model, const std::string& text);
const std::vector<float>& distribution(intptr_t model, const Tokens& text, bool& hit);
void clearSearch(intptr_t model);
}
