// Run from repository root: g++ -O2 -std=c++17 tools/fuxi/frost_match_test.cpp -o /tmp/frost && /tmp/frost
#include <algorithm>
#include <cassert>
#include <chrono>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <random>
#include <string_view>
#include <vector>
#include "../../app/src/main/cpp/fuxi/frost.h"

// Reference: lower_bound to the end of the index at every character.
template<class Add>
void reference(const Frost& table, std::string_view raw, size_t begin, size_t& inspected, Add add) {
    std::string prefix;
    size_t first=0;
    for(size_t i=begin;i<raw.size();++i){
        inspected=std::max(inspected,i+1);
        char c=raw[i];
        prefix.push_back(c>='A' && c<='Z'?c-'A'+'a':c);
        size_t last=table.count;
        while(first<last){
            auto mid=first+(last-first)/2;
            if(table.at(mid).key<prefix)first=mid+1;
            else last=mid;
        }
        if(first==table.count || table.at(first).key.substr(0,prefix.size())!=prefix)return;
        inspected=std::max(inspected,i+2);
        if(i+1<raw.size() && raw[i+1]=='`')continue;
        while(first<table.count){
            auto row=table.at(first);
            if(row.key!=prefix)break;
            add(i+1,row);
            ++first;
        }
    }
}

std::string load(const char* path){
    std::ifstream f(path,std::ios::binary);
    assert(f);
    return {std::istreambuf_iterator<char>(f),{}};
}

void check(const Frost& table){
    std::vector<std::string> inputs={"","a","z","zzzz","niHAO","ni`hao","ab123","ni好","ZHONGguo"};
    std::mt19937 random(17);
    for(int i=0;i<1200;++i){
        std::string key(table.at(random()%table.count).key);
        if(i%3==0)key.resize(1+random()%key.size());
        if(i%4==0)key+="xyz";
        inputs.push_back(key);
    }
    size_t queries=0,hits=0;
    for(const auto& raw:inputs)for(size_t start=0;start<=raw.size();++start){
        size_t a=start,b=start;
        std::vector<std::pair<size_t,Frost::Row>> expected;
        reference(table,raw,start,a,[&](auto end,auto row){expected.emplace_back(end,row);});
        size_t j=0;
        table.match(raw,start,b,[&](auto end,auto row){
            auto [pos,r]=expected.at(j++);
            assert(pos==end && r.key==row.key && r.text==row.text && r.score==row.score && r.correction==row.correction);
        });
        assert(a==b && j==expected.size());
        ++queries;
        hits+=j;
    }
    std::cout<<queries<<" queries, "<<hits<<" rows identical\n";
    auto run=[&](bool old){
        size_t sum=0;
        auto begin=std::chrono::steady_clock::now();
        for(auto& raw:inputs)for(size_t i=0;i<=raw.size();++i){
            size_t visited=i;
            auto add=[&](size_t end,Frost::Row r){sum+=r.text.size()+end;};
            if(old)reference(table,raw,i,visited,add);
            else table.match(raw,i,visited,add);
            sum+=visited;
        }
        auto ms=std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-begin).count();
        return std::make_pair(sum,ms);
    };
    std::vector<double> before,after;
    for(int i=0;i<10;++i){
        auto a=run(i%2==0),b=run(i%2!=0);
        assert(a.first==b.first);
        if(i%2)std::swap(a,b);
        before.push_back(a.second);
        after.push_back(b.second);
    }
    auto median=[](auto v){std::sort(v.begin(),v.end());return (v[4]+v[5])/2;};
    std::cout<<"Median ms: "<<median(before)<<" -> "<<median(after)<<'\n';
}

int main(){
    auto p=load("app/src/main/res/raw/fuxi_pinyin.fxd");
    auto n=load("app/src/main/res/raw/fuxi_natural.fxd");
    Frost pinyin(p.data(),p.size()),natural(n.data(),n.size(),&pinyin);
    check(pinyin);
    check(natural);
}
