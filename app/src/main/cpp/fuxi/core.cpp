#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <memory>
#include <regex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include "style_model.h"
#include "frost.h"
#include "fork/learned_phrases.h"

namespace {
struct Entry {
    std::string text;
    std::string type;
    double score;
};

struct Edge {
    size_t begin, end;
    std::string text, scheme, type;
    double score;
    std::string hint{};
    std::array<uint8_t, 4> widths{};
    const fuxi::LearnedPhrase* learned = nullptr;
};

struct Node {
    std::vector<std::pair<char, uint32_t>> children;
    std::vector<Entry> entries;
};

bool letter(char ch) {
    return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
}

bool digit(char ch) { return ch >= '0' && ch <= '9'; }

char lower(char ch) { return ch >= 'A' && ch <= 'Z' ? ch + ('a' - 'A') : ch; }

// Wubi is the primary scheme, so its edges start ahead of the other decoders.
// Per-user learning (personal choices and FTRL ranking) can move this either way.
double scheme_bonus(std::string_view id) {
    return id == "wubi86" ? 0.7 : 0.0;
}

struct Dictionary {
    std::string id;
    bool prefix = false;
    std::vector<Node> trie{1};
    std::vector<std::pair<std::string, Entry>> words;

    void add(std::string_view code, Entry entry) {
        uint32_t at = 0;
        for (char ch : code) {
            const char key = lower(ch);
            const auto& children = trie[at].children;
            auto found = std::find_if(children.begin(), children.end(),
                [key](const auto& child) { return child.first == key; });
            if (found != children.end()) {
                at = found->second;
                continue;
            }
            const auto child = static_cast<uint32_t>(trie.size());
            trie[at].children.emplace_back(key, child);
            trie.emplace_back();
            at = child;
        }
        trie[at].entries.push_back(std::move(entry));
    }

    void collect(uint32_t node, std::vector<const Entry*>& out, size_t limit) const {
        std::vector<uint32_t> stack{node};
        size_t visited = 0;
        while (!stack.empty() && out.size() < limit && visited < 4000) {
            const auto current = stack.back();
            stack.pop_back();
            ++visited;
            for (const auto& entry : trie[current].entries) {
                out.push_back(&entry);
                if (out.size() == limit) break;
            }
            for (const auto& child : trie[current].children) stack.push_back(child.second);
        }
    }

    void match(std::string_view raw, size_t begin, size_t& inspected,
               std::vector<Edge>& edges) const {
        uint32_t at = 0;
        for (size_t i = begin; i < raw.size(); ++i) {
            inspected = std::max(inspected, i + 1);
            char key = lower(raw[i]);
            const auto& children = trie[at].children;
            auto found = std::lower_bound(children.begin(), children.end(), key,
                [](const auto& child, char value) { return child.first < value; });
            if (found == children.end() || found->first != key) break;
            at = found->second;
            if (i + 1 == raw.size()) inspected = raw.size() + 1;
            else inspected = std::max(inspected, i + 2);
            if (i + 1 < raw.size() && raw[i + 1] == '`') continue;
            for (const auto& entry : trie[at].entries) {
                double score = entry.score;
                if (entry.type == "english" && entry.text != raw.substr(begin, i + 1 - begin)) {
                    score -= 0.22;
                }
                edges.push_back({begin, i + 1, entry.text, id, entry.type, score});
            }
        }
        if (prefix) {
            // A half-typed English word should still offer its completions instead of
            // falling back to unrelated Wubi characters.
            std::string typed;
            for (size_t i = begin; i < raw.size() && raw[i] != '`'; ++i) typed += lower(raw[i]);
            auto cursor = std::lower_bound(words.begin(), words.end(), typed,
                [](const auto& item, const std::string& value) { return item.first < value; });
            size_t added = 0;
            for (; cursor != words.end() && added < 8; ++cursor) {
                if (cursor->first.compare(0, typed.size(), typed) != 0) break;
                edges.push_back({begin, raw.size(), cursor->second.text, id, cursor->second.type,
                                 cursor->second.score - 1.2});
                ++added;
            }
        }
    }

    std::vector<Edge> complete_wubi(std::string_view raw, size_t start) const {
        const auto typed = raw.substr(start);
        if (id != "wubi86" || typed.size() != 3) return {};
        uint32_t node = 0;
        std::string code;
        for (const char key : typed) {
            const auto ch = lower(key);
            const auto& children = trie[node].children;
            const auto found = std::lower_bound(children.begin(), children.end(), ch,
                [](const auto& child, char value) { return child.first < value; });
            if (found == children.end() || found->first != ch) return {};
            node = found->second;
            code += ch;
        }
        std::vector<Edge> completions;
        for (const auto& [key, child] : trie[node].children) {
            if (!letter(key)) continue;
            for (const auto& entry : trie[child].entries) {
                completions.push_back({start, raw.size(), entry.text, id, entry.type, entry.score, code + key});
            }
        }
        std::stable_sort(completions.begin(), completions.end(), [](const auto& a, const auto& b) {
            return a.score > b.score;
        });
        if (completions.size() > 8) completions.resize(8);
        return completions;
    }
};

std::string quote(std::string_view value) {
    const char hex[] = "0123456789abcdef";
    std::string result = "\"";
    for (unsigned char ch : value) {
        if (ch == '\\' || ch == '"') result += '\\';
        if (ch < 32) {
            result += "\\u00";
            result += hex[ch >> 4];
            result += hex[ch & 15];
        } else {
            result += static_cast<char>(ch);
        }
    }
    return result + '"';
}

std::string personal_key(const std::string& scheme, std::string_view code,
                         const std::string& value) {
    return scheme + '\t' + std::string(code) + '\t' + value;
}

struct Path {
    double score;
    const Edge* edge = nullptr;
    const Path* tail = nullptr;
};

void write_path(std::ostream& out, const Path& path, bool lattice = false) {
    std::vector<const Edge*> edges;
    for (auto item = &path; item && item->edge; item = item->tail) edges.push_back(item->edge);
    // Consecutive level-one Wubi shortcuts form one phrase whose inside is still split
    // into characters, so the candidate window shows 我要 while the decoder keeps 我|要.
    struct Phrase {
        std::vector<const Edge*> chars;
        bool shortcuts = false;
    };
    std::vector<Phrase> phrases;
    for (const auto* edge : edges) {
        const bool shortcut = edge->scheme == "wubi86" && edge->end - edge->begin == 1 && edge->type == "short";
        if (shortcut && !phrases.empty() && phrases.back().shortcuts) {
            phrases.back().chars.push_back(edge);
        } else {
            Phrase phrase;
            phrase.chars.push_back(edge);
            phrase.shortcuts = shortcut;
            phrases.push_back(phrase);
        }
    }
    out << "{\"score\":" << path.score << ",\"segments\":[";
    for (size_t i = 0; i < phrases.size(); ++i) {
        if (i) out << ',';
        const auto& chars = phrases[i].chars;
        if (lattice && chars.size()==1) out << "{\"edgeScore\":" << chars.front()->score << ",";
        else out << "{";
        std::string text,spelling;
        for (const auto* edge : chars) { text += edge->text; spelling += edge->hint; }
        out << "\"begin\":" << chars.front()->begin << ",\"end\":" << chars.back()->end
            << ",\"text\":" << quote(text) << ",\"scheme\":" << quote(chars.front()->scheme)
            << ",\"type\":" << quote(chars.front()->type) << ",\"hint\":" << quote(spelling)
            << ",\"chars\":[";
        if (const auto* learned = chars.front()->learned) {
            size_t at = chars.front()->begin;
            for (const auto& part : learned->parts) {
                if (at != chars.front()->begin) out << ',';
                out << "{\"begin\":" << at << ",\"end\":" << at+part.code.size()
                    << ",\"text\":" << quote(part.text) << ",\"scheme\":" << quote(part.scheme) << '}';
                at += part.code.size();
            }
        } else if (chars.front()->widths[0]) {
            const auto& phrase = *chars.front();
            size_t offset = 0, begin = phrase.begin;
            for (auto length : phrase.widths) {
                if (!length) break;
                if (offset) out << ',';
                size_t end = offset + 1;
                while (end < text.size() && (static_cast<unsigned char>(text[end]) & 0xc0) == 0x80) ++end;
                out << "{\"begin\":" << begin << ",\"end\":" << begin + length
                    << ",\"text\":" << quote(text.substr(offset, end - offset))
                    << ",\"scheme\":" << quote(phrase.scheme) << '}';
                begin += length;
                offset = end;
            }
        } else for (size_t j = 0; j < chars.size(); ++j) {
            if (j) out << ',';
            out << "{\"begin\":" << chars[j]->begin << ",\"end\":" << chars[j]->end
                << ",\"text\":" << quote(chars[j]->text) << ",\"scheme\":" << quote(chars[j]->scheme) << '}';
        }
        out << "]}";
    }
    out << "]}";
}

size_t next_character(std::string_view raw, size_t at) {
    do { ++at; } while (at < raw.size() && (static_cast<unsigned char>(raw[at]) & 0xc0) == 0x80);
    return at;
}

size_t protected_end(const std::string& raw, size_t start) {
    static const std::regex pattern(
        R"((https?://[^\s<>]+|[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}|c\+\+))",
        std::regex::icase);
    if (start && (letter(raw[start - 1]) || digit(raw[start - 1]))) return start;
    std::match_results<std::string::const_iterator> match;
    if (!std::regex_search(raw.begin() + start, raw.end(), match, pattern,
                           std::regex_constants::match_continuous)) return start;
    size_t end = start + match.length();
    if (raw.compare(start, 7, "http://") == 0 || raw.compare(start, 8, "https://") == 0 ||
        raw.find("://", start) < end) {
        while (end > start && std::string_view(".,!?;:)]}").find(raw[end - 1]) != std::string_view::npos) --end;
        for (size_t j = start; j < end; ++j) {
            if (static_cast<unsigned char>(raw[j]) >= 128) return j;
        }
    }
    return end;
}

size_t number_end(std::string_view input, size_t begin) {
    size_t end = begin;
    if (!digit(input[end])) return begin;
    while (end < input.size() && digit(input[end])) ++end;
    if (end + 1 < input.size() && input[end] == '.' && digit(input[end + 1])) {
        ++end;
        while (end < input.size() && digit(input[end])) ++end;
    }
    if (end < input.size() && input[end] == '%') ++end;
    return end;
}

struct CachedEdges {
    size_t inspected = 0;
    std::vector<Edge> edges;
};

struct Engine {
#ifdef FX_CAPTURE_GRAPH
    // The mobile search consumes the original graph, never the pruned JSON menu.
    bool capture=false;
    std::vector<std::vector<Edge>> captured;
#endif
    int english_case=0;
    int mixed_mask=7;
    bool match_natural=false;
    struct Suggestion { std::string text, scheme; size_t end; };
    std::vector<Suggestion> suggestions;
    std::string format_english(std::string text,std::string_view typed) const {
        if(!english_case)return text;
        bool first=true;
        for(size_t k=0;k<text.size();++k) {
            if(!letter(text[k])){first=true;continue;}
            bool upper=english_case==1 || (english_case==3 && first) ||
                (english_case==4 && k<typed.size() && typed[k]>='A' && typed[k]<='Z');
            text[k]=lower(text[k])-(upper?'a'-'A':0);
            first=false;
        }
        return text;
    }
    std::vector<Dictionary> dictionaries;
    std::optional<Frost> frost, natural;
    // The index contains complete syllables only. Cache the most frequent
    // characters under each initial for the half-entered final syllable.
    std::array<std::vector<Frost::Row>,26> initials;
    const std::vector<Frost::Row>& initial_candidates(char initial) {
        auto& rows = initials[lower(initial)-'a'];
        if (!rows.empty()) return rows;
        size_t inspected = 0;
        for (char final='a'; final<='z'; ++final) {
            natural->match(std::string{lower(initial),final},0,inspected,
                [&](size_t end,const Frost::Row& row) {
                    if (end==2 && next_character(row.text,0)==row.text.size()) rows.push_back(row);
                });
        }
        std::stable_sort(rows.begin(),rows.end(),[](auto& a,auto& b){return a.score>b.score;});
        std::unordered_set<std::string_view> seen;
        rows.erase(std::remove_if(rows.begin(),rows.end(),[&](auto& r){return !seen.insert(r.text).second;}),rows.end());
        if (rows.size()>50) rows.resize(50);
        return rows;
    }
    std::unordered_map<std::string, double> personal;
    std::unordered_map<std::string, double> ranking;
    std::vector<CachedEdges> cache;
    std::string previous, result;
    std::unique_ptr<StyleModel> style;
    // Secondary search only. The Wubi table assigns almost identical weights
    // to common and obscure characters. Recover a length-neutral unigram
    // signal from compile_dicts.py's full Pinyin entries, without adding edges.
    std::unordered_map<std::string, double> word_prior;
    std::unordered_map<std::string, double> phrase_cost;
    std::unordered_set<std::string> phrase_prefix;

    void index_word(const Entry& entry) {
        size_t count = 0;
        for (size_t i = 0; i < entry.text.size(); i = next_character(entry.text, i)) ++count;
        if (count < 2 || count > 4) return;
        auto& score = phrase_cost.try_emplace(entry.text, entry.score).first->second;
        score = std::max(score, entry.score);
        for (size_t i = next_character(entry.text, 0); i < entry.text.size(); i = next_character(entry.text, i))
            phrase_prefix.insert(entry.text.substr(0, i));
    }

    // Traverse actual single-character matches, pruning at word boundaries.
    // The new edge consumes only the keys typed, even for noncanonical codes.
    void join_characters(std::vector<std::vector<Edge>>& graph, size_t start) const {
        std::vector<Edge> words;
        std::array<uint8_t, 4> widths{};
        std::string text;
        size_t budget = 256;
        auto walk = [&](auto& self, size_t at, size_t depth, double penalty) -> void {
            if (at >= graph.size() || !budget || depth == widths.size()) return;
            for (const auto& ch : graph[at]) {
                if (ch.scheme != "wubi86" || ch.end - at > 4 || ch.text.empty() ||
                    next_character(ch.text, 0) != ch.text.size()) continue;
                if (!budget) break;
                --budget;
                const auto old = text.size();
                text += ch.text;
                widths[depth] = static_cast<uint8_t>(ch.end - at);
                const bool secondary = std::any_of(graph[at].begin(), graph[at].end(), [&](const Edge& e) {
                    return e.scheme == ch.scheme && e.end == ch.end && e.score > ch.score &&
                           !e.text.empty() && next_character(e.text, 0) == e.text.size();
                });
                const auto cost = penalty + (secondary ? 1.65 : 0.0);
                const auto known = phrase_cost.find(text);
                // Two level-one keys already have their own shortcut handling.
                if (known != phrase_cost.end() && ch.end - start >= 3) {
                    const auto same = [&](const Edge& e) {
                        return e.end == ch.end && e.scheme == ch.scheme && e.text == text;
                    };
                    if (std::none_of(graph[start].begin(), graph[start].end(), same) &&
                        std::none_of(words.begin(), words.end(), same)) {
                        const auto prior = word_prior.find(text);
                        const double freq = prior == word_prior.end() ? 0.0 : prior->second;
                        const double score = known->second + scheme_bonus(ch.scheme) + 0.65 * freq - cost;
                        words.push_back({start, ch.end, text, ch.scheme, "composed", score, {}, widths});
                    }
                }
                if (phrase_prefix.count(text)) self(self, ch.end, depth + 1, cost);
                widths[depth] = 0;
                text.resize(old);
            }
        };
        walk(walk, start, 0, 0.0);
        for (auto& word : words) graph[start].push_back(std::move(word));
    }

    void build_prior() {
        const Dictionary *wubi = nullptr, *pinyin = nullptr;
        for (const auto& d : dictionaries) {
            if (d.id == "wubi86") wubi = &d;
            if (d.id == "pinyin") pinyin = &d;
        }
        if (!wubi || (!pinyin && !frost)) return;
        for (const auto& node : wubi->trie)
            for (const auto& entry : node.entries) word_prior.try_emplace(entry.text, -1.6);
        if (frost) {
            for (size_t i = 0; i < frost->count; ++i) {
                const auto row = frost->at(i);
                if (row.correction || row.key.find('`') != std::string_view::npos) continue;
                add_prior(std::string(row.text), row.key.size(), row.score);
            }
            return;
        }
        std::vector<std::pair<uint32_t, size_t>> stack{{0, 0}};
        while (!stack.empty()) {
            auto [node, length] = stack.back();
            stack.pop_back();
            for (const auto& [key, child] : pinyin->trie[node].children)
                if (key != '`') stack.emplace_back(child, length + 1);
            for (const auto& entry : pinyin->trie[node].entries) {
                if (entry.type != "full") continue;
                add_prior(entry.text, length, entry.score);
            }
        }
    }

    void add_prior(const std::string &text, size_t length, double score) {
        auto match = word_prior.find(text);
        if (match == word_prior.end()) return;
        const auto chars = std::count_if(text.begin(), text.end(),
            [](unsigned char c) { return (c & 0xc0) != 0x80; });
        // Remove the spelling and syllable bonuses. Words and single
        // characters come from separate tables with different scales.
        const double freq = score - std::min(3.6, 0.30 * length) - 1.34 * (chars - 1);
        const double prior = freq + (chars == 1 ? 0.85 : 2.0);
        match->second = std::max(match->second, std::min(1.2, prior));
    }

    void load(const char* id, const char* file) {
        std::ifstream in{std::filesystem::u8path(file)};
        load(id, in);
    }

    void load(const char* id, std::istream& in) {
        if (std::string_view(id).empty() || std::string_view(id).find_first_of("\t\r\n") != std::string_view::npos ||
            std::string_view(id) == "raw" || std::string_view(id) == "literal" ||
            std::any_of(dictionaries.begin(), dictionaries.end(), [id](const auto& d) { return d.id == id; })) {
            throw std::runtime_error("Invalid or duplicate scheme identifier");
        }
        if (!in) throw std::runtime_error("Cannot open dictionary");
        Dictionary dict;
        dict.id = id;
        dict.prefix = false;
        std::string line;
        while (std::getline(in, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            const auto first = line.find('\t');
            const auto second = line.find('\t', first + 1);
            const auto third = line.find('\t', second + 1);
            if (first == 0 || first == std::string::npos || second == std::string::npos ||
                third == std::string::npos || second == first + 1) {
                throw std::runtime_error("Invalid dictionary row");
            }
            double score = std::stod(line.substr(third + 1));
            if (!std::isfinite(score)) throw std::runtime_error("Invalid dictionary score");
            dict.add(std::string_view(line).substr(0, first),
                {line.substr(first + 1, second - first - 1), line.substr(second + 1, third - second - 1), score});
            if (dict.prefix) {
                std::string key = line.substr(0, first);
                for (auto& ch : key) ch = lower(ch);
                dict.words.push_back({key, {line.substr(first + 1, second - first - 1),
                                            line.substr(second + 1, third - second - 1), score}});
            }
        }
        for (auto& node : dict.trie) std::sort(node.children.begin(), node.children.end());
        if (dict.prefix) std::sort(dict.words.begin(), dict.words.end(),
            [](const auto& a, const auto& b) { return a.first < b.first; });
        if (dict.id == "wubi86")
            for (const auto& node : dict.trie)
                for (const auto& entry : node.entries) index_word(entry);
        dictionaries.push_back(std::move(dict));
        if (std::string_view(id) == "wubi86" || std::string_view(id) == "pinyin") build_prior();
        cache.clear();
        previous.clear();
    }

    // A key supplies a set of letters. Walk only prefixes present in a
    // dictionary, with a bounded search per position, instead of 4^n strings.
    std::vector<std::string> groups;
    void grouped_edges(size_t start,size_t end,const char* exclusive,std::vector<Edge>& out) {
        const auto enabled=[&](const std::string& id,int bit) {
            return *exclusive ? id==exclusive : (mixed_mask&bit)!=0;
        };
        auto frost_edges=[&](const Frost& table,const char* id) {
            size_t budget=2400;
            auto walk=[&](auto&& self,size_t pos,size_t lo,size_t hi)->void {
                if(pos>=end || lo>=hi || pos-start>=24) return;
                const size_t depth=pos-start;
                auto symbol=[&](size_t index) {
                    auto key=table.at(index).key;
                    return key.size()<=depth ? char(0) : key[depth];
                };
                auto bound=[&](int target) {
                    size_t a=lo,b=hi;
                    while(a<b) {
                        size_t m=a+(b-a)/2;
                        if(symbol(m)<target) a=m+1;
                        else b=m;
                    }
                    return a;
                };
                for(char c:groups[pos]) {
                    if(budget==0) return;
                    --budget;
                    const auto a=bound(lower(c)),b=bound(lower(c)+1);
                    if(a==b) continue;
                    for(size_t k=a;k<b && k<a+40;++k) {
                        const auto row=table.at(k);
                        if(row.key.size()!=depth+1) break;
                        out.push_back({start,pos+1,std::string(row.text),id,
                            row.correction?"correction":"full",row.score,std::string(row.key)});
                    }
                    self(self,pos+1,a,b);
                }
            };
            walk(walk,start,0,table.count);
        };
        if(frost && enabled("pinyin",2)) frost_edges(*frost,"pinyin");
        if(natural && enabled("natural",8)) frost_edges(*natural,"natural");
        for(const auto& d:dictionaries) {
            if(!enabled(d.id,d.id=="wubi86"?1:d.id=="pinyin"?2:d.id=="natural"?8:4)) continue;
            std::string code;
            size_t budget=2400;
            auto walk=[&](auto&& self,size_t pos,uint32_t node)->void {
                if(pos>=end || pos-start>=24) return;
                const auto& children=d.trie[node].children;
                for(char c:groups[pos]) {
                    if(budget==0) return;
                    --budget;
                    const auto found=std::lower_bound(children.begin(),children.end(),lower(c),
                        [](const auto& pair,char value){ return pair.first<value; });
                    if(found==children.end() || found->first!=lower(c)) continue;
                    code+=c;
                    const auto& entries=d.trie[found->second].entries;
                    for(size_t k=0;k<entries.size() && k<40;++k) {
                        const auto& entry=entries[k];
                        out.push_back({start,pos+1,entry.text,d.id,entry.type,entry.score,code});
                    }
                    self(self,pos+1,found->second);
                    code.pop_back();
                }
            };
            walk(walk,start,0);
        }
        if(out.size()>160) {
            std::partial_sort(out.begin(),out.begin()+160,out.end(),[](const Edge& a,const Edge& b) {
                return a.score>b.score;
            });
            out.resize(160);
        }
    }

    void decode(const char* input, size_t start, const char* exclusive, size_t position = SIZE_MAX,
                bool complete = false, const fuxi::PhraseIndex* phrases = nullptr) {
        const std::string raw = input;
        const size_t n = raw.size();
        if (n > 2048 || start > n || (start < n && (static_cast<unsigned char>(raw[start]) & 0xc0) == 0x80)) {
            throw std::runtime_error("Invalid composition range (limit: 2048 UTF-8 bytes)");
        }
        size_t shared = 0;
        const bool grouped=!groups.empty() && groups.size()==n;
        const bool use_natural = *exclusive ? std::string_view(exclusive)=="natural" : (mixed_mask & 8)!=0;
        if (match_natural!=use_natural) {
            match_natural=use_natural;
            cache.clear();
            previous.clear();
        }
        while (shared < n && shared < previous.size() && raw[shared] == previous[shared]) ++shared;
        const bool same = raw == previous;
        cache.resize(n);
        for (auto& item : cache) {
            if (!same && item.inspected > shared) item = {};
        }
        previous = raw;

        std::vector<std::vector<Edge>> graph(n);
        std::vector<bool> boundary(n + 1, true);
        std::vector<size_t> literals(n, 0);
        for (size_t i = start; i < n;) {
            size_t end = protected_end(raw, i);
            if (end == i) end = number_end(raw, i);
            if (end > i) {
                literals[i] = end;
                for (size_t j = i + 1; j < end; ++j) boundary[j] = false;
                i = end;
            } else {
                end = next_character(raw, i);
                for (size_t j = i + 1; j < end; ++j) boundary[j] = false;
                i = end;
            }
        }
        size_t literal_begin = n;
        size_t word_end = n;
        for (size_t offset = n; offset > start;) {
            const size_t i = --offset;
            if (!boundary[i]) continue;
            auto& edges = graph[i];
            auto push_literal = [&](size_t end, const char* scheme, double score) {
                edges.push_back({i, end, raw.substr(i, end - i), scheme, scheme, score});
            };
            if (literals[i]) {
                push_literal(literals[i], "literal", 0.0);
                literal_begin = i;
                word_end = i;
                continue;
            }
            const auto ch = raw[i];
            if (!letter(ch) && !digit(ch) && ch != '`') {
                push_literal(next_character(raw, i), "literal", 0.0);
                literal_begin = i;
                word_end = i;
                continue;
            }
            if (i > start && (ch == '`' || raw[i - 1] == '`')) continue;
            if (word_end <= i) word_end = literal_begin;
            push_literal(word_end, "raw", -2.0 - 0.45 * (word_end - i));
            if (i + 1 < word_end && raw[i + 1] != '`') push_literal(i + 1, "raw", -3.3);

            CachedEdges ambiguous;
            auto& item = grouped ? ambiguous : cache[i];
            if (grouped) grouped_edges(i,word_end,exclusive,item.edges);
            else if (!item.inspected) {
                item.inspected = i + 1;
                if (frost) frost->match(raw, i, item.inspected, [&](size_t end, const Frost::Row &row) {
                    item.edges.push_back({i, end, std::string(row.text), "pinyin",
                                          row.correction ? "correction" : "full", row.score});
                });
                if (match_natural && natural) natural->match(raw, i, item.inspected, [&](size_t end, const Frost::Row &row) {
                    item.edges.push_back({i, end, std::string(row.text), "natural", "full", row.score});
                });
                for (const auto& dict : dictionaries) dict.match(raw, i, item.inspected, item.edges);
            }
            // EXCLUSIVE mode applies to the whole input area, not just its first position.
            const bool exclusive_only = *exclusive != '\0';
            for (auto edge : item.edges) {
                const int bit = edge.scheme == "wubi86" ? 1 : edge.scheme == "pinyin" ? 2 : edge.scheme == "natural" ? 8 : 4;
                if (!exclusive_only && !(mixed_mask & bit)) continue;
                if (edge.end > word_end || !boundary[edge.end] ||
                    (exclusive_only && edge.scheme != exclusive)) continue;
                edge.score += scheme_bonus(edge.scheme);
                edges.push_back(std::move(edge));
            }
            // Never cache partial edges with exact matches. Typing the final
            // key, deleting it or changing schemes must replace them immediately.
            if (exclusive_only && match_natural && natural && i+1==n && letter(ch)) {
                size_t begin=i;
                while (begin>start && letter(raw[begin-1])) --begin;
                if ((i-begin)%2==0) {
                    for (char initial : grouped ? groups[i] : std::string(1,ch)) {
                        if(!letter(initial)) continue;
                        for (const auto& row : initial_candidates(initial))
                            edges.push_back({i,n,std::string(row.text),"natural","completion",row.score-0.4,std::string(1,initial)});
                    }
                }
            }
            if (!grouped && i + 1 < word_end && (!exclusive_only ? (mixed_mask & 1) : std::string_view(exclusive) == "wubi86"))
                join_characters(graph, i);
            // Personal words are real paths at every offset, not just extra
            // menu rows. Never store them in the shared dictionary cache.
            if (phrases) {
                for (size_t end=i+2; end<=word_end && end<=i+48; ++end) {
                    const auto code = std::string_view(raw).substr(i,end-i);
                    const auto found = phrases->lower_bound(code);
                    if (found == phrases->end() || found->first.compare(0,code.size(),code)!=0) break;
                    if (found->first.size()!=code.size() || !boundary[end]) continue;
                    for (const auto& p : found->second) {
                        if ((exclusive_only && p.scheme!=exclusive) ||
                            std::none_of(dictionaries.begin(),dictionaries.end(),
                                [&](const Dictionary& d){return d.id==p.scheme;})) continue;
                        double score = 0;
                        size_t at = i;
                        for (const auto& part : p.parts) {
                            const auto next = at + part.code.size();
                            const auto& options = graph[at];
                            const auto hit = std::find_if(options.begin(),options.end(),[&](const Edge& e){
                                return e.end==next && e.scheme==p.scheme && e.text==part.text;
                            });
                            score += hit==options.end() ? -1.5 : hit->score;
                            at = next;
                        }
                        const double boost = std::min(3.5, 0.7 + 1.25*std::log(double(p.count)));
                        const auto existing = std::find_if(edges.begin(), edges.end(), [&](const Edge& e) {
                            return e.end==end && e.scheme==p.scheme && e.text==p.text;
                        });
                        if (existing!=edges.end()) {
                            existing->score = std::max(existing->score,score)+boost;
                            existing->learned = &p;
                            existing->type = "learned";
                        } else {
                            edges.push_back({i,end,p.text,p.scheme,"learned",score+boost,{}, {},&p});
                        }
                    }
                }
            }
            for (auto& edge : edges) {
                if(english_case && (edge.scheme=="english" ||
                        (edge.scheme=="raw" && std::string_view(exclusive)=="english"))){
                    edge.text=format_english(edge.text,std::string_view(raw).substr(i,edge.end-i));
                }
                if (edge.scheme == "raw") continue;
                auto bias = personal.find(personal_key(edge.scheme,
                    std::string_view(raw).substr(i, edge.end - i), edge.text));
                if (bias != personal.end()) edge.score += bias->second;
                if (!ranking.empty()) {
                    const std::string prefix = edge.scheme + '|';
                    for (const auto& feature : {prefix, prefix + edge.type,
                                                prefix + "choice|" + raw.substr(i, edge.end - i) + "|" + edge.text,
                                                prefix + std::to_string(std::min<size_t>(8, edge.end - edge.begin))}) {
                        const auto feature_weight = ranking.find(feature);
                        if (feature_weight != ranking.end()) edge.score += feature_weight->second;
                    }
                }
            }
        }

        constexpr size_t beam_width = 12;
        constexpr size_t menu_limit = 50;
        auto prior_score = [&](const Edge& edge) {
            if (edge.scheme != "wubi86") return 0.0;
            const auto prior = word_prior.find(edge.text);
            if (prior == word_prior.end()) return 0.0;
            // Level-one shortcuts already carry a frequency bonus.
            return edge.end == edge.begin + 1 ? std::min(0.25, prior->second) : prior->second;
        };
        const auto better = [](const Path& a, const Path& b) {
            if (a.score != b.score) return a.score > b.score;
            if (a.edge->end != b.edge->end) return a.edge->end > b.edge->end;
            if (a.edge->text != b.edge->text) return a.edge->text < b.edge->text;
            return a.edge->scheme < b.edge->scheme;
        };
        std::vector<Path> menu;
        auto search = [&](size_t width, bool alternative) {
          std::vector<std::vector<Path>> beams(n + 1);
          beams[n].push_back({0.0});
          for (size_t offset = n; offset > start;) {
            const auto i = --offset;
            auto& beam = beams[i];
            std::vector<Path> continuations;
            for (const auto& edge : graph[i]) {
                const auto& suffix = beams[edge.end];
                if (suffix.empty()) continue;
                const double score = edge.score + (alternative ? prior_score(edge) : 0.0);
                continuations.push_back({score + suffix.front().score, &edge, &suffix.front()});
            }
            if (!alternative && i == start) menu = continuations;
            const auto count = std::min(width, continuations.size());
            std::partial_sort(continuations.begin(), continuations.begin() + count, continuations.end(), better);
            for (size_t j = 0; j < count; ++j) {
                const auto* edge = continuations[j].edge;
                const double score = edge->score + (alternative ? prior_score(*edge) : 0.0);
                for (const auto& tail : beams[edge->end]) beam.push_back({score + tail.score, edge, &tail});
            }
            std::partial_sort(beam.begin(), beam.begin() + std::min(width, beam.size()), beam.end(), better);
            if (beam.size() > width) beam.resize(width);
          }
          return beams;
        };
        auto beams = search(beam_width, false);
        // Best path from the start to every position. It lets the trailing phrase be
        // presented together with the complete sentence it would produce.
        struct Prefix {
            double score = -1e18;
            const Edge* edge = nullptr;
            size_t from = 0;
        };
        std::vector<Prefix> prefix(n + 1);
        prefix[start].score = 0.0;
        for (size_t i = start; i < n; ++i) {
            if (prefix[i].score <= -1e17) continue;
            for (const auto& edge : graph[i]) {
                if (beams[edge.end].empty()) continue;
                const auto value = prefix[i].score + edge.score;
                if (value > prefix[edge.end].score) prefix[edge.end] = {value, &edge, i};
            }
        }
        struct Trailing {
            const Edge* edge;
            double score;
            std::string full;
            size_t begin;
            std::string text;
        };
        std::vector<Trailing> trailing;
        for (size_t i = start; i < n; ++i) {
            if (prefix[i].score <= -1e17) continue;
            for (const auto& edge : graph[i]) {
                if (edge.end != n) continue;
                std::string full;
                size_t segments = 1;
                bool shortcuts = edge.scheme == "wubi86" && edge.end - edge.begin == 1 && edge.type == "short";
                for (size_t at = i; at > start && prefix[at].edge; at = prefix[at].from) {
                    full.insert(0, prefix[at].edge->text);
                    ++segments;
                    if (prefix[at].edge->scheme != "wubi86" ||
                        prefix[at].edge->end - prefix[at].edge->begin != 1 ||
                        prefix[at].edge->type != "short") {
                        shortcuts = false;
                    }
                }
                full += edge.text;
                double score = prefix[i].score + edge.score;
                size_t begin = edge.begin;
                std::string text = edge.text;
                if (shortcuts && segments == 2) {
                    // The whole run is one phrase: expose it as a single candidate.
                    begin = start;
                    text = full;
                }
                trailing.push_back({&edge, score, std::move(full), begin, std::move(text)});
            }
        }
        std::stable_sort(trailing.begin(), trailing.end(), [](const Trailing& a, const Trailing& b) {
            if (a.score != b.score) return a.score > b.score;
            if (a.edge->text != b.edge->text) return a.edge->text < b.edge->text;
            return a.edge->scheme < b.edge->scheme;
        });
        std::vector<const Trailing*> trailing_menu;
        for (const auto& item : trailing) {
            const bool seen = std::any_of(trailing_menu.begin(), trailing_menu.end(),
                [&item](const Trailing* other) {
                    return other->edge->text == item.edge->text && other->edge->begin == item.edge->begin;
                });
            if (seen) continue;
            trailing_menu.push_back(&item);
            if (trailing_menu.size() == menu_limit) break;
        }
        std::ostringstream out;
        out << "{\"beam\":[";
        for (size_t i = 0; i < beams[start].size(); ++i) {
            if (i) out << ',';
            write_path(out, beams[start][i], true);
        }
        out << "],\"sentences\":[";
        std::sort(menu.begin(), menu.end(), better);
        auto style_score = [&](const Path& path) {
            if (!style) return 0.0;
            std::string sentence;
            std::vector<StyleModel::Span> spans;
            for (const Path* part = &path; part && part->edge; part = part->tail) {
                const auto& edge = *part->edge;
                sentence += edge.text;
                spans.push_back({edge.scheme, edge.type, edge.text, edge.end - edge.begin});
            }
            return style->score(sentence, spans);
        };
        if (style) {
            const auto last = menu.begin() + std::min(menu.size(), menu_limit);
            for (auto it = menu.begin(); it != last; ++it) it->score += style_score(*it);
            std::stable_sort(menu.begin(), last, better);
        }
        // Keep competing segmentations even when they start with the same
        // phrase. The transformer always receives the original path costs.
        std::vector<std::vector<Path>> alternatives;
        if (n - start >= 4 && n - start <= 256 && !menu.empty()) {
            std::vector<std::string> texts;
            auto offer = [&](Path path) {
                if (texts.size() == 8) return;
                std::string text;
                path.score = 0;
                for (auto part = static_cast<const Path*>(&path); part && part->edge; part = part->tail) {
                    const auto& edge = *part->edge;
                    if (edge.scheme == "raw") return;
                    // Keep abbreviation expansions and case variants available
                    // manually, without letting them crowd out Chinese paths.
                    if (edge.scheme == "english" && raw.compare(edge.begin, edge.end - edge.begin, edge.text) &&
                        (!english_case || format_english(raw.substr(edge.begin,edge.end-edge.begin),
                            std::string_view(raw).substr(edge.begin,edge.end-edge.begin))!=edge.text)) return;
                    text += edge.text;
                    path.score += edge.score;
                }
                if (text.empty() || std::find(texts.begin(), texts.end(), text) != texts.end()) return;
                if (!texts.empty()) out << ',';
                texts.push_back(std::move(text));
                path.score += style_score(path);
                write_path(out, path);
            };
            offer(menu.front());
            if (!word_prior.empty() && (!*exclusive || std::string_view(exclusive) == "wubi86")) {
                alternatives = search(4, true);
                for (const auto& path : alternatives[start]) offer(path);
            }
            for (const auto& path : menu) {
                if (texts.size() >= 6) break;
                offer(path);
            }
            for (const auto& path : beams[start]) offer(path);
            for (const auto& path : menu) offer(path);
            // A clear frequency win can be shown before the async reply.
            // Keep single-word matches and manual choices out of this shortcut.
            if (!alternatives.empty() && !alternatives[start].empty() && n - start >= 7 &&
                menu.front().edge->end != n && personal.empty()) {
                double baseline = 0;
                for (const Path* p = &menu.front(); p && p->edge; p = p->tail)
                    baseline += p->edge->score + prior_score(*p->edge);
                auto best = alternatives[start].front();
                size_t words = 0;
                bool chinese = true;
                for (const Path* p = &best; p && p->edge; p = p->tail) {
                    chinese &= p->edge->scheme == "wubi86" || p->edge->scheme == "pinyin" || p->edge->scheme == "natural";
                    ++words;
                }
                if (chinese && words >= 3 && best.score > baseline + 2.0) {
                    best.score = menu.front().score + 0.01;
                    menu.insert(menu.begin(), best);
                }
            }
        }
        out << "],\"menu\":[";
        if (complete && exclusive[0] == '\0') {
            // Reserve a visible row for an exact two-key Wubi match before the menu cap.
            const auto short_wubi = std::find_if(menu.begin(), menu.end(), [start](const Path& path) {
                const auto& edge = *path.edge;
                return edge.scheme == "wubi86" && edge.type == "short" && edge.end - start == 2;
            });
            const auto visible = menu.begin() + std::min<size_t>(2, menu.size());
            if (short_wubi != menu.end() && short_wubi > visible) std::rotate(visible, short_wubi, short_wubi + 1);
        }
        std::vector<Edge> completions;
        if (!grouped && complete && (exclusive[0] == '\0' ? (mixed_mask & 1) : std::string_view(exclusive) == "wubi86")) {
            for (const auto& dictionary : dictionaries) {
                if (dictionary.id == "wubi86") completions = dictionary.complete_wubi(raw, start);
            }
        }
        const auto raw_option = std::find_if(menu.begin(), menu.end(), [start, &graph](const Path& path) {
            return path.edge->scheme == "raw" && !graph[start].empty() && path.edge == &graph[start].front();
        });
        std::vector<const Edge*> seen;
        for (const auto& item : menu) {
            const auto* edge = item.edge;
            if (std::any_of(seen.begin(), seen.end(), [edge](const Edge* other) {
                return edge->end == other->end && edge->text == other->text && edge->scheme == other->scheme;
            })) continue;
            if (!seen.empty()) out << ',';
            write_path(out, item);
            seen.push_back(edge);
            if (seen.size() + completions.size() >= menu_limit - 1) break;
        }
        for (const auto& edge : completions) {
            if (std::any_of(seen.begin(), seen.end(), [&edge](const Edge* exact) {
                return exact->end == edge.end && exact->scheme == edge.scheme && exact->text == edge.text;
            })) continue;
            if (!seen.empty()) out << ',';
            write_path(out, {edge.score, &edge});
            seen.push_back(&edge);
        }
        if (raw_option != menu.end() && std::find(seen.begin(), seen.end(), raw_option->edge) == seen.end()) {
            if (!seen.empty()) out << ',';
            write_path(out, *raw_option);
        }
        // Reserve one complete path per possible trailing boundary, independent
        // of how many high-frequency synonyms occupy the ordinary menu.
        out << "],\"tails\":[";
        std::unordered_set<size_t> starts;
        for (const auto& item : trailing) {
            if (starts.size() >= 10) break;
            if (item.edge->scheme=="raw" || starts.count(item.edge->begin)) continue;
            std::vector<Path> chain;
            chain.reserve(n-start+1);
            chain.push_back({item.score,item.edge});
            for (size_t at=item.edge->begin; at>start && prefix[at].edge; at=prefix[at].from) {
                if (prefix[at].edge->scheme=="raw") { chain.clear(); break; }
                chain.push_back({item.score,prefix[at].edge,&chain.back()});
            }
            if (chain.empty()) continue;
            if (!starts.empty()) out << ',';
            starts.insert(item.edge->begin);
            write_path(out,chain.back(),true);
        }
        suggestions.clear();
        for (const auto* e : seen) suggestions.push_back({e->text, e->scheme, e->end});
        out << "],\"last\":[";
        for (size_t i = 0; i < trailing_menu.size(); ++i) {
            const auto& item = *trailing_menu[i];
            if (i) out << ',';
            out << "{\"begin\":" << item.begin << ",\"end\":" << item.edge->end
                << ",\"text\":" << quote(item.text) << ",\"scheme\":" << quote(item.edge->scheme)
                << ",\"type\":" << quote(item.edge->type) << ",\"full\":" << quote(item.full)
                << ",\"score\":" << item.score << '}';
        }
        out << "],\"at\":[";
        if (position != SIZE_MAX && position >= start && position < n && boundary[position] &&
            prefix[position].score > -1e17) {
            std::vector<Trailing> at;
            for (const auto& edge : graph[position]) {
                if (beams[edge.end].empty()) continue;
                std::string full;
                for (size_t j = position; j > start && prefix[j].edge; j = prefix[j].from) {
                    full.insert(0, prefix[j].edge->text);
                }
                full += edge.text;
                for (const Path* item = &beams[edge.end].front(); item && item->edge; item = item->tail) {
                    full += item->edge->text;
                }
                const double score = prefix[position].score + edge.score + beams[edge.end].front().score;
                at.push_back({&edge, score, std::move(full), edge.begin, edge.text});
            }
            std::stable_sort(at.begin(), at.end(), [](const Trailing& a, const Trailing& b) {
                if (a.score != b.score) return a.score > b.score;
                return a.edge->text < b.edge->text;
            });
            const size_t limit = (std::min)(at.size(), menu_limit);
            for (size_t i = 0; i < limit; ++i) {
                const auto& item = at[i];
                if (i) out << ',';
                out << "{\"begin\":" << item.begin << ",\"end\":" << item.edge->end
                    << ",\"text\":" << quote(item.text) << ",\"scheme\":" << quote(item.edge->scheme)
                    << ",\"type\":" << quote(item.edge->type) << ",\"full\":" << quote(item.full)
                    << ",\"score\":" << item.score << '}';
            }
        }
        out << "]}";
        result = out.str();
#ifdef FX_CAPTURE_GRAPH
        if(capture && !start && !phrases && !grouped){
            // The guided decoder uses this graph for both its forward estimates
            // and its deadline tail. Calibrate ambiguous Wubi spans once, on
            // the private capture only. Composed words already carry this prior.
            for(auto& row:graph)for(auto& e:row){
                if(e.scheme!="wubi86" || (e.type!="short" && e.type!="full") ||
                   (e.begin==0 && e.end==n) || e.learned)continue;
                e.score+=0.65*prior_score(e);
            }
            captured=std::move(graph);
        }
#endif
    }
};
}

#ifdef _WIN32
#define FUXI_API extern "C" __declspec(dllexport)
#else
#define FUXI_API extern "C" __attribute__((visibility("default")))
#endif

FUXI_API Engine* fuxi_create() noexcept {
    try { return new Engine; } catch (...) { return nullptr; }
}
FUXI_API void fuxi_destroy(Engine* engine) noexcept { delete engine; }
FUXI_API void fuxi_english_case(Engine* engine,int mode) noexcept {
    if(engine)engine->english_case=mode;
}
FUXI_API int fuxi_load(Engine* engine, const char* id, const char* path) noexcept {
    try { engine->load(id, path); return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API int fuxi_load_style(Engine* engine, const char* path) noexcept {
    try { engine->style = std::make_unique<StyleModel>(std::filesystem::u8path(path)); return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API const char* fuxi_result(Engine* engine) noexcept { return engine->result.c_str(); }
FUXI_API int fuxi_decode(Engine* engine, const char* raw, size_t start, const char* scheme) noexcept {
    try { engine->decode(raw, start, scheme); return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API int fuxi_decode_menu(Engine* engine, const char* raw, size_t start, const char* scheme) noexcept {
    try { engine->decode(raw, start, scheme, SIZE_MAX, true); return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API int fuxi_decode_phrases(Engine* engine, const char* raw, size_t start, const char* scheme,
                                const fuxi::PhraseIndex* phrases) noexcept {
    try { engine->decode(raw, start, scheme, SIZE_MAX, true, phrases); return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API int fuxi_decode_at(Engine* engine, const char* raw, size_t start, const char* scheme,
                            size_t position) noexcept {
    try { engine->decode(raw, start, scheme, position); return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API int fuxi_learn(Engine* engine, const char* scheme, const char* code,
                        const char* text, double score) noexcept {
    try { engine->personal[personal_key(scheme, code, text)] = score; return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API int fuxi_rank(Engine* engine, const char* feature, double weight) noexcept {
    try { engine->ranking[feature] = weight; return 1; }
    catch (const std::exception& error) { engine->result = error.what(); return 0; }
}
FUXI_API void fuxi_clear(Engine* engine) noexcept { engine->personal.clear(); engine->ranking.clear(); }
