#pragma once
// Include after core.cpp. No decoder-wide learning state is modified by a query.
#include "fxscore.h"
#include <chrono>
#include <map>
namespace {
struct Preference {
    std::string scheme,code,text;
    int frequency;
    bool custom;
};
struct SearchStats { int evaluations=0,hits=0,visited=0,rounds=0,completedByDP=0; bool expired=false; };
using Lattice=std::vector<std::vector<Edge>>;
struct Guided {
    double decoder=0,language=0,user=0;
    size_t position=0,offset=0;
    std::vector<const Edge*> path;
    fxlang::Tokens text;
    double score() const {return decoder+1.10*language/(1.+text.size())+user;}
};
static std::vector<Guided> guidedSearch(Lattice& graph,const std::string& code,intptr_t model,
        const std::string& left,const std::vector<Preference>& preferences,SearchStats& stats,
        int milliseconds=95,int maxEvaluations=384,fxlang::SearchControl control={}){
    stats=SearchStats{};
    using Clock=std::chrono::steady_clock;
    const auto until=Clock::now()+std::chrono::milliseconds(milliseconds);
    const size_t n=code.size();
    if(control.stale() || !model || n<2 || n>1024 || graph.size()!=n)return {};
    // D is the original edge score. U is a bounded prior local to this request.
    std::unordered_map<std::string,double> bonus;
    for(const auto& p:preferences){
        if(p.code.empty()||p.text.empty()||p.frequency<1||p.text.size()>96)continue;
        const auto key=personal_key(p.scheme,p.code,p.text);
        bonus[key]=std::max(bonus[key],std::min(3.,.88*std::log1p(p.frequency)+(p.custom?.45:0.)));
        if(!p.custom)continue;
        for(size_t i=code.find(p.code);i!=std::string::npos;i=code.find(p.code,i+1)){
            const size_t end=i+p.code.size();
            if(std::any_of(graph[i].begin(),graph[i].end(),[&](const Edge& e){
                return e.end==end&&e.scheme==p.scheme&&e.text==p.text;}))continue;
            // Only add explicitly stored code/text pairs. Calibrate against the best
            // same-scheme dictionary decomposition of this exact span.
            std::vector<double> dp(end+1,-INFINITY);dp[i]=0;
            for(size_t j=i;j<end;++j)if(std::isfinite(dp[j]))
                for(auto& e:graph[j])if(e.end<=end&&e.scheme==p.scheme&&e.type!="personal")
                    dp[e.end]=std::max(dp[e.end],dp[j]+e.score);
            graph[i].push_back({i,end,p.text,p.scheme,"personal",std::isfinite(dp[end])?dp[end]-.5:-2.});
        }
    }
    struct Arc {const Edge* e;double user;fxlang::Tokens tokens;};
    std::vector<std::vector<Arc>> arcs(n);
    std::vector<const Arc*> bestTail(n,nullptr);
    std::vector<double> suffix(n+1,-INFINITY);
    suffix[n]=0;
    for(size_t i=n;i-->0;){
        size_t bestIndex=0;
        for(auto& e:graph[i]){
            if(e.begin!=i||e.end<=i||e.end>n||!std::isfinite(suffix[e.end])||
               e.scheme=="raw"||e.scheme=="literal"||e.type=="correction"||
               (!e.hint.empty()&&e.hint!=code.substr(i,e.end-i)))continue;
            auto tokens=fxlang::edgeTokens(model,e.text);
            if(tokens.empty()||tokens.size()>32)continue;
            auto it=bonus.find(personal_key(e.scheme,std::string_view(code).substr(i,e.end-i),e.text));
            // A frequent one-key character is weak evidence for the entire
            // composition. Do not reward a path merely for using many short edges.
            double u=it==bonus.end()?0:it->second*double(e.end-i)/n;
            const double tail=e.score+u+suffix[e.end];
            if(tail>suffix[i]){suffix[i]=tail;bestIndex=arcs[i].size();}
            arcs[i].push_back({&e,u,std::move(tokens)});
        }
        // Take pointers only after this row has stopped growing.
        if(!arcs[i].empty())bestTail[i]=&arcs[i][bestIndex];
    }
    if(!std::isfinite(suffix[0]))return {};
    // Up to 128 editor tokens. Remaining positions are reserved for the draft.
    auto context=fxlang::tokenize(model,left);
    if(context.size()>128)context.erase(context.begin(),context.end()-128);
    struct State:Guided {
        const Arc* inside=nullptr;
        double estimate=0;
    };
    std::vector<State> beam(1);
    std::vector<Guided> finished;
    auto better=[](const State& a,const State& b){
        if(a.estimate!=b.estimate)return a.estimate>b.estimate;
        return a.position>b.position;
    };
    // Token-synchronous expansion. Each prefix distribution scores every outgoing
    // edge before pruning. An unfinished word must emit all its remaining tokens.
    Clock::duration perRow{};
    for(int depth=0;depth<128 && !beam.empty();++depth){
        if(Clock::now()>=until){stats.expired=true;break;}
        std::vector<fxlang::Tokens> batch;
        for(const auto& b:beam){
            auto prefix=context;
            prefix.insert(prefix.end(),b.text.begin(),b.text.end());
            if(std::find(batch.begin(),batch.end(),prefix)==batch.end())batch.push_back(std::move(prefix));
        }
        // Never evaluate only the first segmentation in a round. Prefixes
        // with identical text share the distribution even at different offsets.
        const int missing=fxlang::missingRows(model,batch);
        const auto roundStart=Clock::now();
        // Cache hits consume neither model passes nor the estimated cost of a
        // cold row. Only stop between rounds, never midway through a beam.
        if(missing>maxEvaluations-stats.evaluations ||
           (missing && perRow.count()>0 && roundStart+perRow*missing>=until)){
            stats.expired=true;
            break;
        }
        // Replaying only the cached root can starve ambiguous prefixes on
        // slow CPUs. Allow one fresh batch if the request is still current.
        // Superseded requests remain interruptible from the first layer.
        if(control.stale())return {};
        if(stats.evaluations>0)control.deadline=until;
        if(missing && !fxlang::tryPrefill(model,batch,control)){
            if(control.stale())return {};
            stats.expired=true;
            break;
        }
        std::vector<State> next;
        for(const auto& b:beam){
            fxlang::Tokens prefix=context;
            prefix.insert(prefix.end(),b.text.begin(),b.text.end());
            bool hit=false;
            const auto& logp=fxlang::distribution(model,prefix,hit);
            if(hit)stats.hits++;else stats.evaluations++;
            auto extend=[&](const Arc& arc){
                ++stats.visited;
                auto& e=*arc.e;
                int token=arc.tokens[b.offset];
                // Center log probabilities at language-specific background levels.
                // Token contributions are invariant to word boundaries.
                const bool latin=e.scheme=="english";
                const double delta=token<4?0:std::clamp(double(logp[token])+(latin?2.7:5.4),-4.,4.)*(latin?.42:1.);
                const bool first=!b.inside;
                const double estimate=b.decoder+b.user+(first?e.score+arc.user:0)+1.10*(b.language+delta)/(2.+b.text.size())+suffix[e.end];
                if(next.size()>=9 && estimate<next.back().estimate && (e.end!=n || b.offset+1<arc.tokens.size()))return;
                State s=b;
                if(first){s.path.push_back(&e);s.decoder+=e.score;s.user+=arc.user;s.position=e.end;}
                s.language+=delta;s.text.push_back(token);s.estimate=estimate;
                s.inside=++s.offset<arc.tokens.size()?&arc:nullptr;
                if(!s.inside)s.offset=0;
                if(!s.inside&&s.position==n){
                    finished.push_back(s);
                }else{
                    // Cap siblings before the global cut. A flood of segmentations
                    // emitting one common character cannot evict every other root.
                    int siblings=0;
                    auto last=next.end();
                    for(auto it=next.begin();it!=next.end();++it)
                        if(it->text==s.text){last=it;++siblings;}
                    if(siblings==3){
                        if(!better(s,*last))return;
                        next.erase(last);
                    }
                    auto where=std::upper_bound(next.begin(),next.end(),s,better);
                    next.insert(where,std::move(s));
                    if(next.size()>9)next.pop_back();
                }
            };
            if(b.inside)extend(*b.inside);else for(auto& a:arcs[b.position])extend(a);
        }
        if(missing)perRow=(Clock::now()-roundStart)/missing;
        ++stats.rounds;
        beam.clear();
        // One model evaluation per distinct text prefix. Keep several legal
        // segmentations even when they share the first emitted character.
        std::map<fxlang::Tokens,int> seen;
        for(auto& s:next){
            if(seen.size()>=3 && !seen.count(s.text))continue;
            if(seen[s.text]++>=3)continue;
            beam.push_back(std::move(s));
        }
    }
    if(stats.expired && stats.rounds>0){
        // Complete only legal spans from the last fully scored frontier. A
        // partially emitted word has already paid its D and U exactly once.
        // Unscored tokens contribute zero centered evidence, not invented logits.
        for(auto& b:beam){
            if(b.inside)b.text.insert(b.text.end(),b.inside->tokens.begin()+b.offset,b.inside->tokens.end());
            while(b.position<n && b.text.size()<=128){
                auto* a=bestTail[b.position];
                if(!a)break;
                b.path.push_back(a->e);
                b.decoder+=a->e->score;
                b.user+=a->user;
                b.text.insert(b.text.end(),a->tokens.begin(),a->tokens.end());
                b.position=a->e->end;
            }
            if(b.position==n && b.text.size()<=128){
                finished.push_back(b);
                ++stats.completedByDP;
            }
        }
    }
    std::stable_sort(finished.begin(),finished.end(),[](const Guided& a,const Guided& b){return a.score()>b.score();});
    // Keep distinct surface forms ahead of alternate segmentations of the
    // same text, without merging paths on token ids (OOV words can collide).
    std::unordered_set<std::string> seen;
    std::vector<Guided> unique,other;
    for(auto& path:finished){
        std::string text;
        for(auto* e:path.path)text+=e->text;
        (seen.insert(text).second?unique:other).push_back(std::move(path));
        if(unique.size()==12)break;
    }
    for(auto& path:other)if(unique.size()<12)unique.push_back(std::move(path));
    finished=std::move(unique);
    return finished;
}
static std::string guidedJson(const std::vector<Guided>& paths){
    std::ostringstream out;out<<"[";
    for(size_t j=0;j<paths.size();++j){
        if(j)out<<",";
        const auto& path=paths[j];
        std::vector<Path> links(path.path.size()+1);
        for(size_t i=path.path.size();i-->0;)links[i]={path.score(),path.path[i],&links[i+1]};
        write_path(out,links.front(),true);
    }
    out<<"]";return out.str();
}
}
