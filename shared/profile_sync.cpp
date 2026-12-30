// Both clients take a transactional snapshot of the local profile before merging.
// A per-installation counter is monotone within one generation. A forget starts
// a new generation. Priority changes are independent of typing frequency.
#include <algorithm>
#include <charconv>
#include <map>
#include <stdexcept>
#include <sstream>
#include <string>
#include <vector>
#include <tuple>
#include <cstdint>

namespace fxs {
using std::string;
using Key=std::tuple<string,string,string>;
using Rows=std::map<Key,struct Entry>;
constexpr size_t limit=32*1024*1024;
void require(bool ok) { if(!ok) throw std::invalid_argument("Invalid Fuxi profile"); }
bool id(const string& s) {return s.size()==32 && s.find_first_not_of("0123456789abcdef")==string::npos;}
int number(const string& s,int lo,int hi) {
    int x=0;
    auto r=std::from_chars(s.data(),s.data()+s.size(),x);
    require(r.ec==std::errc() && r.ptr==s.data()+s.size() && x>=lo && x<=hi);
    return x;
}
bool stamp(const string& s) {
    return s=="0" || (s.size()==45 && s.substr(0,13).find_first_not_of("0123456789")==string::npos && id(s.substr(13)));
}
struct Entry {
    int n=0,custom=0,level=0;
    string epoch="0",changed="0";
    std::map<string,int> counters;
    void sum() {
        n=0;
        for(const auto& c:counters) { require(c.second<=1000000000-n); n+=c.second; }
        require(counters.size()<=64 && (n || !custom));
    }
    void combine(const Entry& b) {
        if(b.epoch>epoch) {epoch=b.epoch; counters.clear(); custom=0;}
        if(b.epoch==epoch) {
            for(auto& [device,value]:b.counters) counters[device]=std::max(counters[device],value);
            custom|=b.custom;
        }
        if(b.changed>changed) {changed=b.changed;level=b.level;}
        // Pin conflict resolution demotes 100 to 9 without changing the
        // originating stamp. A replay of that same pin cannot undo the demotion.
        else if(b.changed==changed && level==100 && b.level==9) level=9;
        sum();
    }
};
string checksum(const string& data) {
    uint64_t h=14695981039346656037ULL;
    for(unsigned char c:data) h=(h^c)*1099511628211ULL;
    return std::to_string(h);
}
Rows parse(const string& data,bool snapshot) {
    require(data.size()<=limit && data.find('\0')==string::npos);
    std::istringstream input(data);
    string line;
    if(snapshot) {
        require(bool(std::getline(input,line)) && line=="FXSYNC1 "+checksum(data.substr(line.size()+1)));
    }
    Rows out;
    while(std::getline(input,line)) {
        require(!line.empty() && line.back()!='\t' && line.size()<=4096 && out.size()<200000);
        std::istringstream fields(line);
        std::vector<string> f;
        for(string v;std::getline(fields,v,'\t');) f.push_back(v);
        require(snapshot? (f.size()>=8 && f.size()<=8+64) : f.size()==6);
        require(f[0]=="pinyin" || f[0]=="wubi86" || f[0]=="english");
        require(!f[1].empty() && f[1].size()<=64 && f[1].find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789`")==string::npos);
        require(!f[2].empty() && f[2].size()<=256);
        for(unsigned char c:f[2]) require(c>=32 && c!=127);
        Entry e;
        e.n=number(f[3],0,1000000000);
        e.custom=number(f[4],0,1);
        e.level=f[5]=="100"?100:number(f[5],-9,9);
        if(snapshot) {
            e.epoch=f[6]; e.changed=f[7];
            require(stamp(e.epoch) && stamp(e.changed) && (!e.level || e.changed!="0"));
            for(size_t j=8;j<f.size();++j) {
                const auto d=f[j].substr(0,32);
                require(id(d) && f[j].size()>33 && f[j][32]==':');
                // A device contributes exactly once. Never silently keep its last counter.
                require(e.counters.emplace(d,number(f[j].substr(33),1,1000000000)).second);
            }
            int expected=e.n;
            e.sum(); require(expected==e.n);
        }
        require(out.emplace(Key{f[0],f[1],f[2]},e).second);
    }
    return out;
}
string merge(const string& device,const string& now,const string& before,const string& current,const string& peer) {
    require(id(device) && stamp(now+device));
    auto state=before.empty()?Rows{}:parse(before,true);
    auto actual=parse(current,false);
    for(auto& [k,v]:actual) state.try_emplace(k);
    for(auto& [k,v]:state) {
        const auto& local=actual[k];
        auto tick=[&](const string& old) {
            auto t=std::max(std::stoll(now),std::stoll(old.substr(0,13))+1);
            require(t<=9999999999999LL);
            return std::to_string(t)+device;
        };
        if(local.n<v.n || (v.custom && !local.custom)) {
            v.epoch=tick(v.epoch); v.counters.clear(); v.n=0;
        }
        if(local.n>v.n) v.counters[device]+=local.n-v.n;
        v.custom=local.custom;
        if(v.level!=local.level) {v.changed=tick(v.changed);v.level=local.level;}
        v.sum();
    }
    if(!peer.empty()) for(const auto& [k,v]:parse(peer,true)) state[k].combine(v);
    // Resolve concurrent pins of different words on the same code deterministically.
    std::map<std::pair<string,string>,Entry*> pins;
    for(auto& [k,v]:state) if(v.level==100) {
        auto& winner=pins[{std::get<0>(k),std::get<1>(k)}];
        if(!winner || v.changed>winner->changed) {
            if(winner) winner->level=9;
            winner=&v;
        } else v.level=9;
    }
    string body,diff;
    for(auto& [k,v]:state) {
        const auto& [scheme,code,word]=k;
        auto row=scheme+"\t"+code+"\t"+word+"\t"+std::to_string(v.n)+"\t"+std::to_string(v.custom)+"\t"+std::to_string(v.level);
        auto& old=actual[k];
        if(old.n!=v.n || old.level!=v.level || old.custom!=v.custom) diff+=row+"\n";
        body+=row+"\t"+v.epoch+"\t"+v.changed;
        for(auto& [d,n]:v.counters) body+="\t"+d+":"+std::to_string(n);
        body+='\n';
        require(body.size()+40<=limit && state.size()<=200000);
    }
    return diff+"\fFXSYNC1 "+checksum(body)+"\n"+body;
}
}
#ifdef _WIN32
extern "C" __declspec(dllexport) char* MergeProfile(const char* id,const char* now,const char* before,const char* local,const char* peer) {
    try {
        auto s=fxs::merge(id,now,before,local,peer);
        auto p=new char[s.size()+1](); std::copy(s.begin(),s.end(),p); return p;
    } catch(...) {return nullptr;}
}
extern "C" __declspec(dllexport) void FreeProfile(char* p) {delete[] p;}
#elif defined(__ANDROID__)
#include <jni.h>
extern "C" JNIEXPORT jbyteArray JNICALL Java_cn_fuxi_input_fuxi_ProfileSync_merge(
        JNIEnv* env,jobject,jbyteArray id,jbyteArray now,jbyteArray before,jbyteArray local,jbyteArray peer) {
    try {
        auto read=[&](jbyteArray a){
            std::string s(env->GetArrayLength(a),'\0');
            env->GetByteArrayRegion(a,0,s.size(),reinterpret_cast<jbyte*>(s.data()));
            return s;
        };
        auto s=fxs::merge(read(id),read(now),read(before),read(local),read(peer));
        auto result=env->NewByteArray(s.size());
        if(result)env->SetByteArrayRegion(result,0,s.size(),reinterpret_cast<const jbyte*>(s.data()));
        return result;
    } catch(...) {return nullptr;}
}
#endif
