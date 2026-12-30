#include "../../shared/profile_sync.cpp"
#include <cassert>
#include <iostream>

struct Client {
    std::string name,state,local;
    explicit Client(char ch):name(32,ch){}
    void sync(const std::string& peer="",std::string now="1700000000000"){
        auto result=fxs::merge(name,now,state,local,peer);
        state=result.substr(result.find('\f')+1);
        auto rows=fxs::parse(state,true);
        local.clear();
        for(auto& [key,e]:rows){
            if(e.n==0&&e.level==0)continue;
            const auto& [s,c,w]=key;
            local+=s+"\t"+c+"\t"+w+"\t"+std::to_string(e.n)+"\t"+std::to_string(e.custom)+"\t"+std::to_string(e.level)+"\n";
        }
    }
};
int main(){
    Client a('a'),b('b');
    const std::string k="pinyin\tnihao\t你好\t";
    a.local=k+"4\t1\t100\n";
    b.local=k+"2\t0\t0\n";
    a.sync();b.sync(a.state);a.sync(b.state);
    assert(a.local==k+"6\t1\t100\n" && b.state==a.state);
    auto prev=b.state;b.sync(a.state);assert(prev==b.state);
    a.local=k+"7\t1\t100\n";b.local=k+"8\t1\t-3\n";
    b.sync("","1700000000111");
    a.sync(b.state);b.sync(a.state);
    assert(a.local==k+"9\t1\t-3\n" && a.local==b.local);
    a.local.clear();a.sync("","1700000001000");a.sync(prev);
    b.sync(a.state);
    assert(a.local.empty()&&b.local.empty());
    b.local=k+"1\t0\t0\n";b.sync(prev);a.sync(b.state);
    assert(a.local==b.local && b.local==k+"1\t0\t0\n");
    for(auto bad:{prev.substr(0,prev.size()-1),std::string("ABC"),std::string("FXSYNC1 0\n")}){
        bool failed=false;
        try {a.sync(bad);}catch(const std::exception&){failed=true;}
        assert(failed);
    }
    const auto saved=a.state;
    const auto counter="\t"+a.name+":1";
    const auto row=k+"1\t0\t0\t0\t0"+counter;
    for(const auto& body:{row+counter+"\n",row+"\t\n"}){
        bool failed=false;
        try {a.sync("FXSYNC1 "+fxs::checksum(body)+"\n"+body);}
        catch(const std::invalid_argument&){failed=true;}
        assert(failed && a.state==saved);
    }
    Client c('c'),d('d');
    c.local="wubi86\twq\t你\t0\t0\t100\n";
    d.local="wubi86\twq\t人\t0\t0\t100\n";
    c.sync();
    Client offline=c;
    d.sync(c.state);c.sync(d.state);
    assert(c.state==d.state && c.local.find("人\t0\t0\t100")!=std::string::npos);
    // The winning pin is cleared while a device still holds the original loser.
    d.local="wubi86\twq\t你\t0\t0\t9\n";
    d.sync();
    const auto cleared=d.state, stale=offline.state;
    d.sync(stale);
    offline.sync(cleared);
    assert(d.state==cleared && offline.state==cleared);
    offline.sync(stale);
    assert(offline.state==cleared);
    // An explicit later re-pin must still win.
    offline.local="wubi86\twq\t你\t0\t0\t100\n";
    offline.sync(cleared,"1700000001000");
    d.sync(offline.state);
    assert(d.state==offline.state && d.local==offline.local && d.local.find("100")!=std::string::npos);
    std::cout<<"Profile sync OK: two devices, concurrency, replay, reset, re-learning, validation and pin conflicts\n";
}
