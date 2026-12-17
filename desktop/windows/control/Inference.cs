partial class Center {
    static string Backend(){
        foreach(var family in new[]{"FuxiLang","Student","Qwen"})
            foreach(var device in new[]{"GPU","CPU"}){
                try{using(var ready=System.Threading.EventWaitHandle.OpenExisting(@"Local\Fuxi.Ready."+family+"."+device))
                    if(ready.WaitOne(0))return (family=="Student"?"伏羲小模型":family)+"   ·   "+device;
                }catch(System.Threading.WaitHandleCannotBeOpenedException){}
            }
        return "未加载";
    }
    void Inference(){
        var top=Card(content);
        var header=Add(top,new DockPanel());
        Right(header,Btn("前往训练",()=>ShowPage(5)));
        header.Children.Add(Text("候选排序",18,Ink,true));
        var line=Add(top,Stack(true),14);
        Add(line,Toggle("model_enabled","启用模型排序"),0,32);
        Add(line,Toggle("model_gpu","使用 GPU 加速推理"),0,32);
        var statusLabel=Add(line,Text("",14,Jade,true));
        tick=()=>{statusLabel.Text="当前运行    "+Backend();};tick();
        Add(top,Text("保存后自动切换。关闭 GPU 加速时使用 CPU，切出伏羲后按下方的等待时间卸载。",13,Muted),12);
        var card=Card(content,"选择推理模型");
        var ids=new List<string>{""};
        var labels=new List<string>{"Qwen3  0.6B    ·    609.82 MiB"};
        if(Directory.Exists(Lab)){
            foreach(string path in Directory.GetDirectories(Lab,"run-*").OrderByDescending(p=>p)){
                string id=Path.GetFileName(path);
                var file=new FileInfo(Path.Combine(path,"student.npz"));
                if(!Regex.IsMatch(id,@"^run-\d{8}-\d{6}-\d+$")||!file.Exists||!File.Exists(Path.Combine(path,"report.json")))continue;
                var stamp=DateTime.ParseExact(id.Substring(4,15),"yyyyMMdd-HHmmss",CultureInfo.InvariantCulture);
                var name=File.Exists(Path.Combine(path,"FuxiLang.npz"))?"FuxiLang":"伏羲小模型";
                labels.Add(name+"    ·    "+(file.Length/1048576.0).ToString("F2")+" MiB    ·    "+stamp.ToString("yyyy-MM-dd  HH:mm:ss"));
                ids.Add(id);
            }
        }
        var selector=Add(card,new ComboBox{ItemsSource=labels,SelectedIndex=ids.IndexOf(Get("student_version","")),FontSize=15,Padding=new Thickness(12,8,12,8)},13);
        var description=Add(card,Text("",14,Muted),12);
        var details=Add(card,Stack(),8);
        void Info(){
            details.Children.Clear();
            var index=selector.SelectedIndex;
            if(index<=0){
                description.Text=index==0?"Qwen 根据前文和候选整句评分，可利用之前上屏的内容。":"找不到原来的模型，请重新选择。";
                return;
            }
            description.Text=labels[index].StartsWith("FuxiLang")?"FuxiLang 优先学习中文搭配，结合一至五字片段、候选分数和分词结果排序。":"小模型根据中文搭配、候选分数和分词结果排序。训练完成后，当前选择仍保持不变。";
            try{
                var obj=Json(Path.Combine(Lab,ids[index],"report.json"));
                var zh=(Dictionary<string,object>)((Dictionary<string,object>)obj["metrics"])["zh"];
                Tiles(details,"中文首选 / 已召回",zh["student"]+" / "+zh["recalled"],"中文测试总数",zh["total"].ToString(),"训练候选组",obj["public"].ToString(),"个人样本",obj["personal"].ToString());
            }catch(Exception){description.Text="本版本的评估报告不可用。";}
        }
        selector.SelectionChanged+=(s,e)=>{if(selector.SelectedIndex>=0){Set("student_version",ids[selector.SelectedIndex]);Info();}};
        Info();
        var release=Card(content,"自动释放");
        var row=Add(release,Stack(true),12);
        Add(row,Text("切出伏羲后等待"),0,10);
        var sec=Add(row,Edit(Get("model_release_seconds","60"),70),0,10);
        sec.TextChanged+=(s,e)=>Set("model_release_seconds",sec.Text);
        Add(row,Text("秒    ·    0 秒立即释放，最长 1 小时",14,Muted));
        Add(release,Text("两个模型都支持 NVIDIA GPU。小模型的候选批次很小，用 CPU 可能更快。",13,Muted),12);
    }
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
