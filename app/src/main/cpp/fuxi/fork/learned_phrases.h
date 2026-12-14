#pragma once

#include <algorithm>
#include <map>
#include <string>
#include <vector>

namespace fuxi {
struct Piece {
    std::string scheme, code, text;
};
struct LearnedPhrase {
    std::string scheme, code, text, components;
    std::vector<Piece> parts;
    int count = 0;
};
using PhraseIndex = std::map<std::string, std::vector<LearnedPhrase>, std::less<>>;

// A line describes an actual committed segment. Empty or unsupported lines
// break the run rather than allowing two unrelated words to become adjacent.
inline Piece parse_piece(const std::string& line) {
    const auto a = line.find('\t');
    if (a == std::string::npos) return {};
    const auto b = line.find('\t', a+1);
    if (b == std::string::npos) return {};
    Piece p{line.substr(0,a), line.substr(a+1,b-a-1), line.substr(b+1)};
    if (p.scheme.empty() || p.scheme == "raw" || p.scheme == "literal" || p.scheme == "english" ||
        p.code.empty() || p.code.size() > 48 || p.text.empty() || p.text.size() > 32 ||
        p.code.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != std::string::npos) return {};
    // Exclude punctuation, numbers, Latin text and other literal material.
    for (size_t i=0; i<p.text.size();) {
        auto byte = [&](size_t n) { return static_cast<unsigned char>(p.text[i+n]); };
        const int len = byte(0) >= 0xf0 ? 4 : 3;
        if (byte(0) < 0xe0 || byte(0) > 0xf4 || i+len > p.text.size()) return {};
        unsigned cp = byte(0) & (len == 3 ? 15 : 7);
        for (int j=1; j<len; ++j) {
            if ((byte(j)&0xc0) != 0x80) return {};
            cp = (cp<<6) | (byte(j)&63);
        }
        if (!((cp >= 0x3400 && cp <= 0x4dbf) || (cp >= 0x4e00 && cp <= 0x9fff) ||
              (cp >= 0x20000 && cp <= 0x323af))) return {};
        i += len;
    }
    return p;
}

inline std::vector<Piece> pieces(const std::string& rows) {
    std::vector<Piece> result;
    for (size_t at=0; at<rows.size();) {
        const auto end = rows.find('\n',at);
        result.push_back(parse_piece(rows.substr(at,end-at)));
        if (end == std::string::npos) break;
        at = end+1;
    }
    return result;
}

inline LearnedPhrase combine(const std::vector<Piece>& words, size_t begin, size_t end) {
    LearnedPhrase p;
    if (end > words.size() || end < begin+2 || end > begin+4) return {};
    p.scheme = words[begin].scheme;
    if (p.scheme.empty()) return {};
    for (size_t i=begin; i<end; ++i) {
        const auto& w = words[i];
        if (w.scheme != p.scheme) return {};
        p.code += w.code;
        p.text += w.text;
        p.components += w.scheme + '\t' + w.code + '\t' + w.text + '\n';
        p.parts.push_back(w);
    }
    const auto chars = std::count_if(p.text.begin(),p.text.end(),[](unsigned char c){return (c&0xc0)!=0x80;});
    // Pairs include word + word. Longer runs are for names and short
    // expressions spelled one character at a time, not whole sentences.
    if (p.code.size() > 48 || chars > 8 || (end-begin > 2 && size_t(chars) > end-begin)) return {};
    return p;
}
} // namespace fuxi
