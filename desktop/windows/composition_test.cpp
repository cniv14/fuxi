#define FUXI_COMPOSITION_TEST
#include "text_service.cpp"
#include <iostream>

// Compile this file alone into a diagnostic executable in a staged test folder.
// No key injection, active TSF registration or foreground window is required.
int main(){
    if(!initialize_engine())return 1;
    TextService t;
    t.config_.model_enabled=false;
    auto id=t.session_=rime->create_session();
    if(!id || !rime->select_schema(id,"fuxi"))return 2;
    rime->set_option(id,"fuxi_window",true);
    auto type=[&](std::string_view input){
        for(char c:input){
            if(c==';')t.force_break();
            else if(c=='\t')t.confirm_phrase(true);
            else if(!t.edit_code(c))throw std::runtime_error("unexpected key");
            t.refresh_layout();
        }
    };
    auto spans=[&](size_t cut){
        for(const auto& s:t.segments_)if(s.begin<cut && cut<s.end)return true;
        for(const auto& row:t.candidates_)for(const auto& s:row.parts)
            if(s.begin<cut && cut<s.end)return true;
        return false;
    };
    auto move=[&](size_t at){
        t.caret_code_=at;rime->set_caret_pos(id,at);t.refresh_layout();
    };
    auto check=[&](bool ok,const char* name){
        if(!ok){std::cerr<<"failed: "<<name<<std::endl;std::exit(3);}
        std::cout<<name<<" passed"<<std::endl;
    };
    type("yij");
    check(t.segments_.size()==1 && t.segments_[0].text==L"就是","ordinary phrase");
    move(2);type(";;");
    check(t.breaks_.size()==1 && !spans(2) && std::string(rime->get_input(id))=="yij","middle split and repeat");
    move(0);
    check(!spans(2),"left menu bounded");
    if(t.choose_adjacent(true))check(!spans(2) && t.segments_.back().end==3,"suffix after arrow");
    t.clear_input();
    type("yi;j");
    check(!spans(2) && t.segments_.front().end==2,"end split");
    move(2);t.edit_code(0xff08);t.refresh_layout();move(3);
    check(t.breaks_.empty() && t.segments_.size()==1 && t.segments_[0].text==L"就是","backspace reunites");
    t.clear_input();
    type("yi\tj");
    check(t.confirmed_.size()==1 && t.segments_[0].locked && t.segments_[0].end==2 &&
        t.segments_[0].text==L"就" && !spans(2),"Tab blocks automatic expansion");
    t.clear_input();type("yi");
    check(t.choose_adjacent(true),"nondefault choice");
    auto chosen=t.selected_segment();
    type("\tj");
    check(t.segments_.front().locked && t.segments_.front().text==chosen.text &&
          t.segments_.front().end==chosen.end,"Tab retains highlighted word");
    t.clear_input();type("ni;hao;ma");
    move(0);type("\t");
    check(t.caret_code_==2 && t.confirmed_.front().locked && !spans(2) && !spans(5),"Tab advances and respects breaks");
    move(2);type("\t");
    check(t.confirmed_.size()==2,"successive locks");
    move(0);type("w");
    check(t.confirmed_.size()==2 && t.confirmed_[0].begin==1 && t.breaks_.count(3) && t.breaks_.count(6),"shift following locks");
    move(2);type("a");
    check(t.confirmed_.size()==1 && t.confirmed_[0].begin==4,"release edited lock only");
    t.clear_input();
    check(t.confirmed_.empty() && t.breaks_.empty(),"new composition cleanup");
    return 0;
}
