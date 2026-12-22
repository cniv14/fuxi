#pragma once

#ifdef _WIN32
#include <windows.h>
#include <algorithm>
#include <cmath>
#include <filesystem>
#include <mutex>
#include <string>
#include "learned_phrases.h"

class UserChoices {
    struct Database;
    struct Statement;
    HMODULE dll_ = nullptr;
    Database* db_ = nullptr;
    Statement* priority_=nullptr;
    Statement* read_ = nullptr;
    Statement* write_ = nullptr;
    Statement* remember_ = nullptr;
    Statement* preferred_ = nullptr;
    Statement *add_phrase_ = nullptr, *list_phrases_ = nullptr, *version_ = nullptr;
    Statement *hour_ = nullptr, *term_ = nullptr;
    Statement *sentence_ = nullptr, *extend_ = nullptr;
    long long (*last_id_)(Database*) = nullptr;
    int (*changes_)(Database*) = nullptr;
    int (*integer_)(Statement*,int,int) = nullptr;
    int revision_ = -1;
    fuxi::PhraseIndex index_;
    const unsigned char* (*text_)(Statement*, int) = nullptr;
    int (*exec_)(Database*, const char*, void*, void*, char**) = nullptr;
    std::mutex mutex_;
    int (*close_)(Database*) = nullptr;
    int (*finalize_)(Statement*) = nullptr;
    int (*bind_)(Statement*, int, const char*, int, void (*)(void*)) = nullptr;
    int (*step_)(Statement*) = nullptr;
    int (*reset_)(Statement*) = nullptr;
    int (*count_)(Statement*, int) = nullptr;

    template<class T> T symbol(const char* name) const { return reinterpret_cast<T>(GetProcAddress(dll_, name)); }

    bool bind(Statement* query, const std::string& scheme, const std::string& code, const std::string& text) {
        const std::string* values[] = {&scheme, &code, &text};
        const auto copy = reinterpret_cast<void (*)(void*)>(-1);  // SQLITE_TRANSIENT
        for (int i = 0; i < 3; ++i) if (bind_(query, i + 1, values[i]->data(), static_cast<int>(values[i]->size()), copy)) return false;
        return true;
    }

public:
    ~UserChoices() {
        if (priority_) finalize_(priority_);
        if (read_) finalize_(read_);
        if (write_) finalize_(write_);
        if (remember_) finalize_(remember_);
        if (preferred_) finalize_(preferred_);
        if (add_phrase_) finalize_(add_phrase_);
        if (list_phrases_) finalize_(list_phrases_);
        if (version_) finalize_(version_);
        if (hour_) finalize_(hour_);
        if (term_) finalize_(term_);
        if (sentence_) finalize_(sentence_);
        if (extend_) finalize_(extend_);
        if (db_) close_(db_);
        if (dll_) FreeLibrary(dll_);
    }

    void open(const std::filesystem::path& path) {
        dll_ = LoadLibraryExW(L"winsqlite3.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
        if (!dll_) return;
        const auto open_db = symbol<int (*)(const char*, Database**, int, const char*)>("sqlite3_open_v2");
        const auto exec = symbol<int (*)(Database*, const char*, void*, void*, char**)>("sqlite3_exec");
        const auto prepare = symbol<int (*)(Database*, const char*, int, Statement**, const char**)>("sqlite3_prepare_v2");
        close_ = symbol<decltype(close_)>("sqlite3_close");
        finalize_ = symbol<decltype(finalize_)>("sqlite3_finalize");
        bind_ = symbol<decltype(bind_)>("sqlite3_bind_text");
        step_ = symbol<decltype(step_)>("sqlite3_step");
        reset_ = symbol<decltype(reset_)>("sqlite3_reset");
        count_ = symbol<decltype(count_)>("sqlite3_column_int");
        if (!open_db || !exec || !prepare || !close_ || !finalize_ || !bind_ || !step_ || !reset_ || !count_) return;
        if (open_db(path.u8string().c_str(), &db_, 2 | 4, nullptr)) return;
        exec(db_, "PRAGMA busy_timeout=80", nullptr, nullptr, nullptr);
        if (exec(db_, "CREATE TABLE IF NOT EXISTS choices (scheme TEXT, code TEXT, text TEXT, count INTEGER NOT NULL, "
                      "PRIMARY KEY(scheme, code, text));", nullptr, nullptr, nullptr)) return;
        if (!exec(db_,"CREATE TABLE IF NOT EXISTS priorities(scheme TEXT, code TEXT, text TEXT, level INTEGER, PRIMARY KEY(scheme,code,text))",nullptr,nullptr,nullptr))
            prepare(db_,"SELECT level FROM priorities WHERE scheme=? AND code=? AND text=?",-1,&priority_,nullptr);
        prepare(db_, "SELECT count FROM choices WHERE scheme=? AND code=? AND text=?", -1, &read_, nullptr);
        prepare(db_, "INSERT INTO choices VALUES(?,?,?,1) ON CONFLICT(scheme,code,text) DO UPDATE SET count=count+1", -1, &write_, nullptr);
        if (exec(db_, "CREATE TABLE IF NOT EXISTS corrections (scheme TEXT NOT NULL, code TEXT PRIMARY KEY,"
                      "text TEXT NOT NULL)", nullptr, nullptr, nullptr)) return;
        prepare(db_, "INSERT OR REPLACE INTO corrections(scheme,code,text) VALUES(?,?,?)", -1, &remember_, nullptr);
        prepare(db_, "SELECT 1 FROM corrections WHERE scheme=? AND code=? AND text=?", -1, &preferred_, nullptr);
        text_ = symbol<decltype(text_)>("sqlite3_column_text");
        exec_ = exec;
        if (!text_ || exec(db_, "CREATE TABLE IF NOT EXISTS phrases (scheme TEXT NOT NULL, code TEXT NOT NULL, "
              "text TEXT NOT NULL, components TEXT NOT NULL, count INTEGER NOT NULL, PRIMARY KEY(scheme,code,text))",
              nullptr,nullptr,nullptr)) return;
        prepare(db_, "INSERT INTO phrases(scheme,code,text,components,count) VALUES(?,?,?,?,1) "
                     "ON CONFLICT(scheme,code,text) DO UPDATE SET count=count+1,components=excluded.components",
                -1, &add_phrase_, nullptr);
        prepare(db_, "SELECT components,count FROM phrases WHERE count>0", -1, &list_phrases_, nullptr);
        // The model also writes to this database. Only phrase changes
        // should cause another process to rebuild its dictionary.
        if (exec(db_,
            "CREATE TABLE IF NOT EXISTS phrase_revision(id INTEGER PRIMARY KEY,rev INTEGER NOT NULL);"
            "INSERT OR IGNORE INTO phrase_revision VALUES(1,0);"
            "CREATE TRIGGER IF NOT EXISTS phrase_added AFTER INSERT ON phrases BEGIN "
            "UPDATE phrase_revision SET rev=rev+1 WHERE id=1; END;"
            "CREATE TRIGGER IF NOT EXISTS phrase_changed AFTER UPDATE ON phrases BEGIN "
            "UPDATE phrase_revision SET rev=rev+1 WHERE id=1; END;"
            "CREATE TRIGGER IF NOT EXISTS phrase_removed AFTER DELETE ON phrases BEGIN "
            "UPDATE phrase_revision SET rev=rev+1 WHERE id=1; END;",
            nullptr,nullptr,nullptr)) return;
        prepare(db_, "SELECT rev FROM phrase_revision WHERE id=1", -1, &version_, nullptr);
        integer_ = symbol<decltype(integer_)>("sqlite3_bind_int");
        if (!integer_ || exec(db_,
            "CREATE TABLE IF NOT EXISTS typing_hours(day TEXT,hour INTEGER,chars INTEGER,codes INTEGER,"
            "commits INTEGER,ms INTEGER,timed_chars INTEGER,edits INTEGER,PRIMARY KEY(day,hour));"
            "CREATE TABLE IF NOT EXISTS typing_terms(day TEXT,kind TEXT,term TEXT,count INTEGER,"
            "PRIMARY KEY(day,kind,term));",nullptr,nullptr,nullptr)) return;
        prepare(db_, "INSERT INTO typing_hours VALUES(?,?,?,?,1,?,?,?) ON CONFLICT(day,hour) DO UPDATE SET "
                     "chars=chars+excluded.chars,codes=codes+excluded.codes,commits=commits+1,"
                     "ms=ms+excluded.ms,timed_chars=timed_chars+excluded.timed_chars,edits=edits+excluded.edits",
                -1,&hour_,nullptr);
        prepare(db_, "INSERT INTO typing_terms VALUES(?,?,?,?) ON CONFLICT(day,kind,term) DO UPDATE SET "
                     "count=count+excluded.count",-1,&term_,nullptr);
        last_id_=symbol<decltype(last_id_)>("sqlite3_last_insert_rowid");
        changes_=symbol<decltype(changes_)>("sqlite3_changes");
        if (exec(db_,"CREATE TABLE IF NOT EXISTS training_sentences("
            "id INTEGER PRIMARY KEY AUTOINCREMENT,code TEXT NOT NULL,text TEXT NOT NULL);"
            "CREATE TRIGGER IF NOT EXISTS sentence_limit AFTER INSERT ON training_sentences BEGIN "
            "DELETE FROM training_sentences WHERE id<=NEW.id-5000;END;",nullptr,nullptr,nullptr)) return;
        prepare(db_,"INSERT INTO training_sentences(code,text) VALUES(?1,?2)",-1,&sentence_,nullptr);
        prepare(db_,"UPDATE training_sentences SET code=?1,text=?2 WHERE id=?3",-1,&extend_,nullptr);
    }

    // Append only to our own successfully inserted row. Never resurrect an
    // old sentence after the user cleared the collection in another process.
    int save_sentence(const std::string& code,const std::string& text,int previous) {
        auto* stmt=previous ? extend_ : sentence_;
        if (!stmt || !last_id_ || !changes_ || previous<0 || code.size()<4 || code.size()>100 ||
            code.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ" "\x60")!=std::string::npos ||
            text.empty() || text.size()>144) return 0;
        wchar_t chars[49]{};
        int length=MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,text.data(),int(text.size()),chars,48);
        int chinese=0,latin=0;
        for (int i=0;i<length;++i) {
            auto c=chars[i];
            if (c>=0x4e00 && c<=0x9fff) { ++chinese; latin=0; }
            else if ((c>=L'a' && c<=L'z') || (c>=L'A' && c<=L'Z')) {
                if (++latin>16) return 0;
            } else return 0;
        }
        if (chinese<2 || length<4) return 0;
        const auto copy=reinterpret_cast<void (*)(void*)>(-1);
        bool ok=!bind_(stmt,1,code.c_str(),-1,copy) && !bind_(stmt,2,text.c_str(),-1,copy)
             && (!previous || !integer_(stmt,3,previous)) && step_(stmt)==101 && changes_(db_)==1;
        reset_(stmt);
        return ok ? (previous ? previous : int(last_id_(db_))) : 0;
    }

    bool statistics(const std::vector<fuxi::Piece>& parts, size_t previous, int ms, int edits) {
        if (!hour_ || !term_) return false;
        int chars=0, codes=0;
        std::map<std::pair<std::string,std::string>,int> terms;
        for (size_t i=previous; i<parts.size(); ++i) {
            const auto& p = parts[i];
            if (p.scheme.empty()) continue;
            int n=0;
            for (size_t at=0; at<p.text.size(); ++n) {
                const size_t width = static_cast<unsigned char>(p.text[at])>=0xf0 ? 4 : 3;
                ++terms[{"char",p.text.substr(at,width)}];
                at+=width;
            }
            chars+=n;
            codes+=static_cast<int>(p.code.size());
            terms[{"scheme",p.scheme}]+=n;
            if (n>1 && n<=8) ++terms[{"word",p.text}];
        }
        if (!chars) return true;
        SYSTEMTIME time{};
        GetLocalTime(&time);
        char day[16]{};
        std::snprintf(day,sizeof(day),"%04d-%02d-%02d",time.wYear,time.wMonth,time.wDay);
        bool ok = !bind_(hour_,1,day,-1,reinterpret_cast<void(*)(void*)>(-1)) &&
                  !integer_(hour_,2,time.wHour) && !integer_(hour_,3,chars) && !integer_(hour_,4,codes) &&
                  !integer_(hour_,5,ms) && !integer_(hour_,6,ms>0 ? chars : 0) &&
                  !integer_(hour_,7,edits) && step_(hour_)==101;
        reset_(hour_);
        for (const auto& [key,count] : terms) {
            if (!ok) break;
            ok = bind(term_,day,key.first,key.second) && !integer_(term_,4,count) && step_(term_)==101;
            reset_(term_);
        }
        return ok;
    }

    int phrase_revision() {
        if (!version_) return -1;
        const int revision = step_(version_) == 100 ? count_(version_,0) : -1;
        reset_(version_);
        return revision;
    }

    // Called under decoder_mutex. Only the new words contribute counts when
    // the beginning of this run was already committed in an earlier edit.
    bool record_phrases(const std::string& rows, size_t previous, int ms=-1, int edits=0) {
        if (!add_phrase_ || rows.size()>32768) return false;
        const auto parts = fuxi::pieces(rows);
        std::vector<fuxi::LearnedPhrase> pending;
        for (size_t end = std::max<size_t>(2,previous+1); end<=parts.size(); ++end) {
            for (size_t n=2; n<=4 && n<=end; ++n) {
                auto phrase = fuxi::combine(parts,end-n,end);
                if (!phrase.text.empty()) pending.push_back(std::move(phrase));
            }
        }
        if ((pending.empty() && ms<0) || exec_(db_,"BEGIN IMMEDIATE",nullptr,nullptr,nullptr)) return false;
        const bool current = !pending.empty() && revision_ >= 0 && phrase_revision() == revision_;
        bool ok = true;
        for (const auto& p : pending) {
            ok = bind(add_phrase_,p.scheme,p.code,p.text) &&
                 !bind_(add_phrase_,4,p.components.data(),static_cast<int>(p.components.size()),
                        reinterpret_cast<void (*)(void*)>(-1)) && step_(add_phrase_) == 101;
            reset_(add_phrase_);
            if (!ok) break;
        }
        if (ok && ms>=0) ok=statistics(parts,previous,ms,edits);
        const int committed_revision = current && ok ? phrase_revision() : -1;
        if (!ok || exec_(db_,"COMMIT",nullptr,nullptr,nullptr)) {
            exec_(db_,"ROLLBACK",nullptr,nullptr,nullptr);
            return false;
        }
        if (!pending.empty()) revision_ = -1;
        if (committed_revision >= 0) {
            for (auto& p : pending) {
                auto& bucket = index_[p.code];
                auto it = std::find_if(bucket.begin(),bucket.end(),[&](const auto& item) {
                    return item.scheme == p.scheme && item.text == p.text;
                });
                p.count = it == bucket.end() ? 1 : it->count+1;
                if (it == bucket.end()) bucket.push_back(std::move(p));
                else *it = std::move(p);
            }
            revision_ = committed_revision;
        }
        return true;
    }

    const fuxi::PhraseIndex* phrases() {
        if (!list_phrases_ || !version_) return nullptr;
        const int revision = phrase_revision();
        if (revision >= 0 && revision != revision_) {
            fuxi::PhraseIndex next;
            int status;
            while ((status=step_(list_phrases_)) == 100) {
                const auto* data = text_(list_phrases_,0);
                if (!data) continue;
                auto parts = fuxi::pieces(reinterpret_cast<const char*>(data));
                // An imported Android phrase may not have a recorded internal split.
                auto phrase = fuxi::combine(parts,0,parts.size());
                if (parts.size()==1 && !parts[0].scheme.empty()) {
                    const auto& part=parts[0];
                    phrase={part.scheme,part.code,part.text,"",parts,0};
                }
                if (phrase.code.empty()) continue;
                phrase.count = count_(list_phrases_,1);
                next[phrase.code].push_back(std::move(phrase));
            }
            reset_(list_phrases_);
            if (status == 101) {
                index_.swap(next);
                revision_ = revision;
            }
        }
        return index_.empty() ? nullptr : &index_;
    }

    bool correction(const std::string& scheme, const std::string& code, const std::string& text, bool save) {
        std::lock_guard<std::mutex> guard(mutex_);
        auto stmt = save ? remember_ : preferred_;
        if (!stmt) return false;
        const bool ok = bind(stmt, scheme, code, text) && step_(stmt) == (save ? 101 : 100);
        reset_(stmt);
        return ok;
    }

    int priority(const std::string& scheme,const std::string& code,const std::string& text) {
        std::lock_guard<std::mutex> guard(mutex_);
        if (!priority_) return 0;
        auto n=bind(priority_,scheme,code,text) && step_(priority_)==100 ? count_(priority_,0) : 0;
        reset_(priority_);
        return n;
    }

    double score(const std::string& scheme, const std::string& code, const std::string& text) {
        std::lock_guard<std::mutex> guard(mutex_);
        if (!read_) return 0.0;
        const int count = bind(read_, scheme, code, text) && step_(read_) == 100 ? count_(read_, 0) : 0;
        reset_(read_);
        // A single mistaken pick should not displace an established spelling.
        if (count <= 1) return count == 1 ? 0.55 : 0.0;
        return std::min(5.5, 1.85 * std::log1p(count));
    }

    bool record(const std::string& scheme, const std::string& code, const std::string& text) {
        std::lock_guard<std::mutex> guard(mutex_);
        if (!write_) return false;
        const bool saved = bind(write_, scheme, code, text) && step_(write_) == 101;
        reset_(write_);
        return saved;
    }
};
#endif
