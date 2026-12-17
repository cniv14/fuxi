partial class Center {
    void English(){
        var panel=Card(content,"英文候选大小写");
        Add(panel,Text("应用到自动混输中的英文词和 F9 英语模式。按 Enter 原样上屏时保留实际输入。",13,Muted),9);
        var labels=new[]{"词库原样","仅大写","仅小写","首字母大写","跟随输入"};
        var samples=new[]{"GitHub","GITHUB","github","Github","gitHub"};
        int mode=Number(Get("english_case"),0,4);
        var grid=Add(panel,new UniformGrid{Columns=5},16);
        var buttons=new Button[5];
        var preview=Card(content,"上屏预览");
        Add(preview,Text("输入     打开  +  gitHub  +  仓库",14,Muted),12);
        var demo=Add(preview,Text("",25,Jade,true),10);
        void Refresh(){
            demo.Text="打开"+samples[mode]+"仓库";
            for(int j=0;j<5;j++){
                buttons[j].Background=Paint(mode==j?Jade:Paper);
                buttons[j].Foreground=Paint(mode==j?White:Ink);
            }
        }
        for(int i=0;i<5;i++){
            int k=i;
            buttons[i]=Add(grid,Btn(labels[i]+"\n"+samples[i],()=>{mode=k;Set("english_case",k.ToString());Refresh();}),0,7);
            buttons[i].Height=74;
        }
        Refresh();
        Add(preview,Text("输入 API、GPU 等缩写可选「仅大写」。保留 GitHub、iPhone 等词的常用拼写可选「词库原样」。",13,Muted),15);
    }
}
