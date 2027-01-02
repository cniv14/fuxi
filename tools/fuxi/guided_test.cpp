#define FX_CAPTURE_GRAPH
#include "../../app/src/main/cpp/fuxi/core.cpp"
#include "../../app/src/main/cpp/fuxi/guided.h"
#include <cassert>
#include <iostream>
#ifndef REAL_FXL
namespace fxlang {
Tokens tokenize(intptr_t,const std::string& s){return Tokens(s.begin(),s.end());}
int missingRows(intptr_t,const std::vector<Tokens>& rows){return int(rows.size());}
void prefill(intptr_t,const std::vector<Tokens>&){}
bool tryPrefill(intptr_t,const std::vector<Tokens>&,const SearchControl& control){return !control.stop();}
Tokens edgeTokens(intptr_t h,const std::string& s){return tokenize(h,s);}
const std::vector<float>& distribution(intptr_t,const Tokens& s,bool& hit){
    static std::vector<float> p(256);
    std::fill(p.begin(),p.end(),-10.f);
    p[s.empty()?'a':s.back()=='a'?'z':'x']=-.05f;
    hit=false;
    return p;
}
}
int main(){
    Engine e;e.capture=true;
    std::istringstream a("a\ta\tfull\t0\n");
    e.load("wubi86",a);
    std::ostringstream dict;
    for(char ch='b';ch<='u';ch++)dict<<"b\t"<<ch<<"\tfull\t-0.1\n";
    dict<<"b\tz\tfull\t-1.0\n";
    std::istringstream b(dict.str());e.load("pinyin",b);
    e.decode("ab",0,"");
    assert(e.captured.size()==2);
    auto beam=e.result.substr(0,e.result.find("\"sentences\""));
    assert(beam.find("\"text\":\"z\"")==std::string::npos);
    SearchStats stats;
    auto paths=guidedSearch(e.captured,"ab",1,"",{},stats);
    assert(!paths.empty() && paths.front().path.size()==2 && paths.front().path.back()->text=="z");
    assert(paths.front().path[0]->scheme=="wubi86" && paths.front().path[1]->scheme=="pinyin");
    std::cout<<"Recovered az outside reverse beam, visits="<<stats.visited<<"\n";
    Lattice graph(2);
    graph[0]={{0,1,"a","wubi86","full",1},{0,2,"ax","wubi86","full",2.1}};
    graph[1]={{1,2,"z","wubi86","full",1}};
    auto test=guidedSearch(graph,"ab",1,"",{},stats);
    assert(test.front().path.size()==2);
    graph[0][1].text="az";
    assert(guidedSearch(graph,"ab",1,"",{},stats).front().path.size()==1);
    assert(guidedSearch(graph,"ab",1,"",{{"wubi86","a","a",5,false}},stats).front().path.size()==2);
    assert(guidedSearch(graph,"ab",1,"",{},stats,0).empty());
    Lattice crowded(3);
    for(int i=0;i<32;++i)crowded[0].push_back({0,2,"aa","wubi86","full",1.1});
    crowded[0].push_back({0,1,"x","pinyin","full",.1});
    crowded[1]={{1,2,"x","pinyin","full",0}};
    crowded[2]={{2,3,"z","wubi86","full",1}};
    std::atomic<int64_t> active{21};
    SearchStats limited;
    assert(guidedSearch(crowded,"abc",1,"",{},limited,95,384,{&active,20}).empty());
    assert(limited.evaluations==0 && limited.visited==0);
    assert(!guidedSearch(crowded,"abc",1,"",{},limited,95,384,{&active,21}).empty());
    auto partial=guidedSearch(crowded,"abc",1,"",{},limited,1000,1);
    assert(limited.expired && limited.rounds==1 && limited.completedByDP>0);
    bool alternate=false;
    for(const auto& path:partial){
        size_t end=0;
        for(auto* edge:path.path){assert(edge->begin==end);end=edge->end;}
        assert(end==3 && path.text.size()==3);
        alternate|=path.path.front()->text=="x";
    }
    assert(alternate);
    SearchStats none;
    assert(guidedSearch(crowded,"abc",1,"",{},none,1000,0).empty());
    std::cout<<"OK: crowded prefix diversity and complete paths on budget exhaustion\n";
    graph[1].clear();graph[0].pop_back();
    assert(guidedSearch(graph,"ab",1,"",{},stats).empty());
    assert(guidedSearch(graph,"ab",1,"",{{"wubi86","ab","az",2,true}},stats).size()==1);
    std::cout<<"OK: segmentation, preferences, deadline, incomplete graph, personal phrase\n";
}
#endif
