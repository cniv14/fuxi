#define REAL_FXL
#define FXL_DESKTOP
#include "guided_test.cpp"
#include "../../app/src/main/cpp/fuxi/lang.cpp"
static std::vector<uint8_t> readFile(const std::string& p){
    std::ifstream f(p,std::ios::binary|std::ios::ate);assert(f);
    std::vector<uint8_t> v(f.tellg());f.seekg(0);f.read((char*)v.data(),v.size());return v;
}
int main(int argc,char** argv){
    auto data=readFile(argv[1]);
    auto model=std::make_unique<Decoder>(data.data(),data.size(),true);
    auto id=reinterpret_cast<intptr_t>(model.get());
    if(argc==3 && std::string(argv[2])=="--interrupt"){
        using Clock=std::chrono::steady_clock;
        bool hit=false;
        fxlang::Tokens root={4,5};
        auto reference=fxlang::distribution(id,root,hit);
        std::vector<fxlang::Tokens> branches{{4,5,6},{4,5,7},{4,5,8}};
        fxlang::SearchControl deadline;
        deadline.deadline=Clock::now()+std::chrono::milliseconds(1);
        if(fxlang::tryPrefill(id,branches,deadline))return 2;
        if(model->control || model->branches.size()!=1 || fxlang::missingRows(id,branches)!=3)return 3;
        if(fxlang::distribution(id,root,hit)!=reference || !hit)return 4;
        if(!fxlang::tryPrefill(id,branches,{}))return 5;
        for(auto& t:branches){
            auto z=fxlang::distribution(id,t,hit);
            auto full=fxlang::windowIds(*model,t);
            std::vector<float> raw(model->vocab);
            model->cached=0;
            model->eval(full.data(),int(full.size()),raw.data());
            for(int j=1;j<model->vocab;++j)
                if(std::abs((raw[j]-raw[0])-(z[j]-z[0]))>=1e-4)return 6;
        }
        std::cout<<"OK: interrupted sibling batch, retained parent, clean retry, logit parity"<<std::endl;
        return 0;
    }
    if(argc==3 && std::string(argv[2])=="--batch"){
        for(const int len:{0,5,128}){
            fxlang::clearSearch(id);
            fxlang::Tokens parent(len,6);
            bool hit=false;
            fxlang::distribution(id,parent,hit);
            std::vector<fxlang::Tokens> siblings;
            for(int t:{7,8,9}){siblings.push_back(parent);siblings.back().push_back(t);}
            fxlang::prefill(id,siblings);
            for(auto ids:siblings){
                for(int step=0;step<2;++step){
                    auto z=fxlang::distribution(id,ids,hit);
                    std::vector<float> raw(model->vocab);
                    fxlang::Tokens full{1};
                    full.insert(full.end(),ids.begin(),ids.end());
                    model->cached=0;
                    model->eval(full.data(),int(full.size()),raw.data());
                    for(int j=1;j<model->vocab;++j)
                        assert(std::abs((raw[j]-raw[0])-(z[j]-z[0]))<1e-4);
                    ids.push_back(10);
                }
            }
            std::cout<<"batch parity "<<len<<" OK"<<std::endl;
        }
        return 0;
    }
    std::string root="app/src/main/res/raw/";
    auto f=readFile(root+"fuxi_pinyin.fxd");
    auto engine=std::make_unique<Engine>();auto& e=*engine;
    e.capture=true;e.frost.emplace((char*)f.data(),f.size());
    for(auto w:{"fuxi_wubi86","fuxi_english","extra_pinyin"}){
        std::ifstream file(root+w+".tsv");assert(file);
        if(std::string(w)=="fuxi_wubi86"){
            std::ifstream extra(root+"extra_wubi.tsv");std::stringstream combined;combined<<file.rdbuf()<<extra.rdbuf();
            e.load("wubi86",combined);continue;
        }
        e.load(std::string(w)=="fuxi_english"?"english":std::string(w)=="extra_pinyin"?"pinyin":"wubi86",file);
    }
    if(argc==3 && std::string(argv[2])=="--warm-root"){
        fxlang::clearSearch(id);
        bool hit=false;
        fxlang::distribution(id,{},hit);
        const std::string code="liangzijiuchan";
        e.decode(code.c_str(),0,"",SIZE_MAX,true);
        SearchStats stats;
        auto paths=guidedSearch(e.captured,code,id,"",{},stats,95);
        if(paths.empty())return 7;
        std::string result;
        for(auto* edge:paths.front().path)result+=edge->text;
        std::cout<<"cached root: "<<result<<" new="<<stats.evaluations<<" hits="<<stats.hits<<std::endl;
        return stats.evaluations>0 && stats.hits>0 && result=="量子纠缠"?0:8;
    }
    if(argc==3 && std::string(argv[2])=="--mixed"){
        const std::string base="qjbfkcqriijsj";
        for(const auto& code:{base+"pingguo",base+"agjs",std::string("yij"),std::string("woaishanglexuexi")}){
            const std::string want=code=="yij"?"就是":code=="woaishanglexuexi"?"我爱上了学习":"我最喜欢的水果是苹果";
            e.decode(code.c_str(),0,"",SIZE_MAX,true);
            for(int budget:{1,4,384}){
                fxlang::clearSearch(id);
                SearchStats stats;
                auto paths=guidedSearch(e.captured,code,id,"",{},stats,60000,budget);
                if(paths.empty())return 2;
                std::string result;
                size_t end=0;
                for(auto* edge:paths.front().path){
                    if(edge->begin!=end || edge->end<=end)return 3;
                    result+=edge->text;end=edge->end;
                }
                std::cout<<code<<" budget="<<budget<<" rounds="<<stats.rounds
                    <<" dp="<<stats.completedByDP<<" "<<result<<std::endl;
                if(result!=want || end!=code.size() || !stats.rounds)return 4;
            }
        }
        return 0;
    }
    if(argc==3 && std::string(argv[2])=="--next"){
        std::string text;
        while(std::cin>>text){
            const auto tokens=fxlang::tokenize(id,text);
            int n=0,top1=0,top8=0,unknown=0;
            for(size_t i=1;i<tokens.size();i++){
                ++n;
                if(tokens[i]<4){++unknown;continue;}
                bool hit=false;
                auto& scores=fxlang::distribution(id,fxlang::Tokens(tokens.begin()+i-std::min<size_t>(128,i),tokens.begin()+i),hit);
                int rank=1;
                for(int j=4;j<model->vocab;j++)if(scores[j]>scores[tokens[i]])++rank;
                if(rank==1)++top1;
                if(rank<=8)++top8;
            }
            std::cout<<n<<" "<<top1<<" "<<top8<<" "<<unknown<<"\n";
        }
        return 0;
    }
    if(argc==4){
        std::string code="yijg";
        auto spelling=[](const Guided& s){
            std::string text;
            for(const auto* e:s.path)text+=e->text;
            return text;
        };
        for(int mask:{1,7}){
            e.mixed_mask=mask;
            for(std::string left:{"","这","这也","这就","他","这本来","对我来说这","我的意思","这个问题","人生","我觉得这","明天","对","其实","二减一","一加零","这次的机会","这到底","你说的","所谓的幸福","如果能这样那","三减二","我说的","答案","说到底这","对方","这个数字"}){
                e.decode(code.c_str(),0,mask==1?"wubi86":"",SIZE_MAX,true);
                SearchStats stats;
                auto out=guidedSearch(e.captured,code,id,left,{},stats,500,64);
                if(left.empty() || left=="一加零" || left=="三减二"){
                    assert(out.size()>=2);
                    assert(spelling(out[0])==(left.empty()?"就是":"就是一"));
                    assert(spelling(out[1])==(left.empty()?"就是一":"就是"));
                }
                std::cout<<"mode="<<mask<<" left="<<left<<" ";
                for(auto& r:out)if(spelling(r)=="就是"||spelling(r)=="就是一")std::cout<<spelling(r)<<"="<<r.score()<<" ";
                std::cout<<std::endl;
            }
            for(int side:{0,1,2}){
                std::vector<Preference> prefs=side==0?std::vector<Preference>{{"wubi86","yijg","就是",1,false}}:
                    std::vector<Preference>{{"wubi86","yij","就是",1,false},{"wubi86","g","一",1,false},{"wubi86","yijg","就是一",1,true}};
                if(side==2)prefs.push_back({"wubi86","yijg","就是",5,false});
                e.decode(code.c_str(),0,mask==1?"wubi86":"",SIZE_MAX,true);
                SearchStats stats;
                auto paths=guidedSearch(e.captured,code,id,"",prefs,stats,500,64);
                assert(paths.size()>=2);
                assert(spelling(paths[0])==(side!=1?"就是":"就是一"));
                assert(spelling(paths[1])==(side!=1?"就是一":"就是"));
                std::cout<<"learn "<<mask<<" "<<side<<" ";for(auto& r:paths)std::cout<<spelling(r)<<" ";std::cout<<std::endl;
            }
        }
        return 0;
    }

    if(argc==3 && std::string(argv[2])=="--context"){
        const std::string code="yijg";
        std::string left;
        for(int i=0;i<125;++i)left+="中";
        left+="一加零";
        std::string first;
        for(const auto& text: {left,"他"+left,left}){
            e.decode(code.c_str(),0,"",SIZE_MAX,true);
            SearchStats stats;
            auto start=std::chrono::steady_clock::now();
            auto paths=guidedSearch(e.captured,code,id,text,{},stats,5000,64);
            auto us=std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now()-start).count();
            assert(!paths.empty());
            auto json=guidedJson(paths);
            if(first.empty())first=json;
            assert(first==json);
            std::cout<<us<<" "<<stats.hits<<" "<<stats.evaluations<<" "<<paths.front().path.front()->text<<"\n";
        }
        return 0;
    }
    if(argc==3){
        bool logMode=std::string(argv[2])=="--log";
        std::ofstream file;
        if(!logMode)file.open(argv[2]);
        else e.mixed_mask=7;
        std::ostream& out=logMode?std::cout:file;
        std::string code,goal;
        while(std::cin>>code>>goal){
            fxlang::clearSearch(id);
            for(size_t length=logMode?code.size():2;length<=code.size();length++){
                auto keys=code.substr(0,length);
                e.decode(keys.c_str(),0,"",SIZE_MAX,true);
                const std::string menu="\"menu\":[";
                auto pos=e.result.find(menu);
                assert(pos!=std::string::npos);
                auto end=e.result.find(",\"tails\":",pos);
                auto start=std::chrono::steady_clock::now();
                SearchStats stats;
                auto paths=guidedSearch(e.captured,keys,id,"",{},stats);
                auto us=std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now()-start).count();
                out<<"{\"keys\":"<<quote(keys)<<",\"goal\":"<<quote(length==code.size()?goal:"")
                   <<",\"us\":"<<us<<",\"expired\":"<<stats.expired<<",\"hits\":"<<stats.hits
                   <<",\"eval\":"<<stats.evaluations<<",\"guided\":"<<guidedJson(paths)<<","
                   <<e.result.substr(pos,end-pos)<<"}\n";
            }
        }
        return 0;
    }
    for(std::string code:{"woaishanglexuexi","liangzijiuchan","qjbfkcqriijsjagjs","yij"}){
        e.decode(code.c_str(),0,"",SIZE_MAX,true);
        for(auto& edges:e.captured)edges.erase(std::remove_if(edges.begin(),edges.end(),
          [](const Edge& edge){return edge.text=="学习"||edge.text=="纠缠"||edge.text=="量子"||edge.text=="就是";}),edges.end());
        SearchStats stats;
        auto out=guidedSearch(e.captured,code,id,"",{},stats);
        std::cout<<"ablation "<<code<<": ";
        if(!out.empty())for(auto edge:out.front().path)std::cout<<edge->text<<"/";
        std::cout<<"\n";
        fxlang::clearSearch(id);
    }
    for(auto test:std::vector<std::pair<std::string,std::string>>{
        {"","woaishanglexuexi"},{"","woaishanglexuexi"},{"我爱上了","xuexi"},{"","liangzijiuchan"},
        {"","yij"},{"","qjbfkcqriijsjpingguo"},{"","qjbfkcqriijsjagjs"},{"我最喜欢的水果是","pingguo"},
        {"中国的首都是","beijing"},{"","今天"},{"","jintiantianqi"},{"","woxihuanpython"}}){
        auto& code=test.second;auto& left=test.first;
        if(!letter(code.front()))continue;
        e.decode(code.c_str(),0,"",SIZE_MAX,true);
        auto start=std::chrono::steady_clock::now();
        SearchStats stats;
        auto paths=guidedSearch(e.captured,code,id,left,{},stats);
        std::cout<<code<<" "<<std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now()-start).count()/1000.<<"ms eval="<<stats.evaluations<<" hits="<<stats.hits<<" edges="<<stats.visited<<" ";
        if(paths.empty())std::cout<<"fallback";
        else {
            size_t offset=0;
            for(auto edge:paths[0].path){
                assert(edge->begin==offset);offset=edge->end;
                std::cout<<edge->text<<"/";
            }
            assert(offset==code.size());
            assert(!guidedJson(paths).empty());
        }
        std::cout<<std::endl;
    }
    // Compare branch restores against a cold full forward pass.
    for(auto s:{"我今天下午","我今天晚上","我今天下午好","我今天晚上好","我今天下午好"}){
        const auto tokens=fxlang::tokenize(id,s);
        bool hit=false;
        auto z=fxlang::distribution(id,tokens,hit);
        fxlang::Tokens full{1};full.insert(full.end(),tokens.begin(),tokens.end());
        std::vector<float> raw(model->vocab);
        model->cached=0;
        model->eval(full.data(),full.size(),raw.data());
        for(int i=1;i<model->vocab;++i)assert(std::abs((raw[i]-raw[0])-(z[i]-z[0]))<1e-4);
    }
    if(model->window>128){
        auto history=fxlang::tokenize(id,std::string(128,'a'));
        bool hit=false;
        auto baseline=fxlang::distribution(id,history,hit);
        assert(fxlang::distribution(id,history,hit)==baseline && hit);
        history.back()=6;
        assert(fxlang::distribution(id,history,hit)!=baseline && !hit);
        fxlang::clearSearch(id);
        fxlang::distribution(id,history,hit);
        assert(!hit);
        std::cout<<"128-token history and field reset OK\n";
    }
    std::cout<<"cache parity OK\n";
}
