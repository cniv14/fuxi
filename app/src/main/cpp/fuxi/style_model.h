#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <stdexcept>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

class StyleModel {
public:
    struct Span {
        std::string_view scheme, type, text;
        size_t length;
    };

    explicit StyleModel(const std::filesystem::path& path) {
        std::ifstream stream(path);
        std::string header;
        if (!std::getline(stream, header) || header != "fuxi-style-v1") {
            throw std::runtime_error("Invalid Fuxi style model header");
        }
        for (auto& weight : weights_) {
            if (!(stream >> weight) || !std::isfinite(weight)) throw std::runtime_error("Invalid Fuxi style model weight");
        }
        uint64_t key = 0;
        uint32_t group = 0, speaker = 0;
        double adjustment = 0.0;
        while (stream >> std::hex >> key >> std::dec >> group >> speaker >> adjustment) {
            if (!std::isfinite(adjustment)) throw std::runtime_error("Invalid Fuxi style model feature");
            values_.emplace(key, std::array<double, 3>{std::log1p(group), std::log1p(speaker), adjustment});
        }
        if (!stream.eof() || values_.empty()) throw std::runtime_error("Invalid Fuxi style model data");
    }

    double score(std::string_view input, const std::vector<Span>& spans) const {
        std::vector<std::string_view> run;
        double result = 0.0;
        size_t count = 0;
        for (size_t offset = 0; offset < input.size();) {
            size_t end = offset + 1;
            while (end < input.size() && (static_cast<unsigned char>(input[end]) & 0xc0) == 0x80) ++end;
            const auto token = input.substr(offset, end - offset);
            offset = end;
            if (!word_symbol(token)) { run.clear(); continue; }
            if (run.size() == 4) run.erase(run.begin());
            run.push_back(token);
            for (size_t n = 2; n <= run.size(); ++n) {
                uint64_t hash = UINT64_C(14695981039346656037);
                for (size_t i = run.size() - n; i < run.size(); ++i) {
                    for (unsigned char ch : run[i]) {
                        if (ch >= 'A' && ch <= 'Z') ch += 'a' - 'A';
                        hash = (hash ^ ch) * UINT64_C(1099511628211);
                    }
                }
                ++count;
                const auto match = values_.find(hash);
                if (match == values_.end()) continue;
                const auto& features = match->second;
                const auto start = 2 * (n - 2);
                result += features[0] * weights_[start] + features[1] * weights_[start + 1] + features[2];
            }
        }
        double structure = 0.0;
        std::string previous;
        for (const auto& part : spans) {
            const auto characters = std::count_if(part.text.begin(), part.text.end(), [](unsigned char ch) {
                return (ch & 0xc0) != 0x80;
            });
            const std::string scheme(part.scheme);
            const std::string shape = '\x01' + scheme + '\t' + std::string(part.type) + '\t' +
                std::to_string(part.length) + '\t' + std::to_string(characters);
            structure += adjustment(shape) + adjustment('\x02' + previous + '\t' + scheme);
            previous = scheme;
        }
        return std::clamp(result / std::max<size_t>(1, count) + structure / std::max<size_t>(1, spans.size()), -0.75, 0.75);
    }

private:
    double adjustment(std::string_view feature) const {
        uint64_t hash = UINT64_C(14695981039346656037);
        for (unsigned char byte : feature) hash = (hash ^ byte) * UINT64_C(1099511628211);
        const auto found = values_.find(hash);
        return found == values_.end() ? 0.0 : found->second[2];
    }

    static bool word_symbol(std::string_view token) {
        const auto a = static_cast<unsigned char>(token[0]);
        if (token.size() == 1) return (a >= 'a' && a <= 'z') || (a >= 'A' && a <= 'Z') || (a >= '0' && a <= '9');
        if (token.size() != 3) return false;
        const auto b = static_cast<unsigned char>(token[1]);
        const auto c = static_cast<unsigned char>(token[2]);
        const auto cp = ((a & 15u) << 12) | ((b & 63u) << 6) | (c & 63u);
        return cp >= 0x3400 && cp <= 0x9fff;
    }

    std::array<double, 6> weights_{};
    std::unordered_map<uint64_t, std::array<double, 3>> values_;
};
