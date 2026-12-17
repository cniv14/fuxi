partial class Center {
    Process training;
    string run;
    static Dictionary<string,object> Json(string path){
        var json=new System.Web.Script.Serialization.JavaScriptSerializer();
        return json.Deserialize<Dictionary<string,object>>(File.ReadAllText(path,Encoding.UTF8));
    }
    void Training(){
        var hero=Card(content);var head=Add(hero,new DockPanel());
        var start=Btn("一键训练",StartTraining,true);Right(head,start);
        head.Children.Add(Text("FuxiLang   ·   中文优先",18,Ink,true));
        Add(hero,Text("使用已缓存的 Qwen 评分和本机整句训练。完成后，可在「模型推理」手动选择新版本。",13,Muted),7);
        var progress=Add(hero,new ProgressBar{Minimum=0,Maximum=100,Height=5,Foreground=Paint(Jade),BorderThickness=new Thickness(0)},10);
        progress.Visibility=Visibility.Collapsed;
        var note=Add(hero,Text("",13,Jade),6);
        string latest=Path.Combine(Lab,"latest.json");
        if(File.Exists(latest)){
            var obj=Json(latest);
            var metrics=(Dictionary<string,object>)obj["metrics"];
            var all=(Dictionary<string,object>)metrics["all"];
            note.Text=$"最近训练    {obj["created"].ToString().Replace('T',' ')}     ·     公开样本 {obj["public"]} 组     ·     个人样本 {obj["personal"]} 组";
            var modelName=obj.ContainsKey("name")?obj["name"].ToString():"小模型";
            Tiles(content,modelName+" 体积",(Convert.ToDouble(obj["size_kib"])/1024).ToString("F2")+" MiB","CPU 中位评分",Convert.ToDouble(all["student_ms"]).ToString("F2")+" ms",
                "纯中文训练组",obj.ContainsKey("chinese")?obj["chinese"].ToString():"—","Qwen 显存约",obj["teacher_gpu_mib"]+" MiB");
            var p=Card(content);
            var t=Add(p,new DockPanel());
            Right(t,Btn("打开结果目录",()=>{
                var path=Path.GetDirectoryName((string)obj["path"]);
                if(!Directory.Exists(path))throw new DirectoryNotFoundException("结果目录已移动");
                Process.Start("explorer.exe","\""+path+"\"");
            }));
            t.Children.Add(Text("留出集首选准确率",16,Ink,true));
            var grid=Add(p,new UniformGrid{Columns=5},9);
            foreach(var name in new[]{"类型","进入候选 / 总数","基础词库","Qwen",modelName})Add(grid,Text(name,13,Muted),1);
            foreach(var group in new[]{"zh","mixed","all"}){
                var values=(Dictionary<string,object>)metrics[group];
                int hits=Convert.ToInt32(values["recalled"]);
                Add(grid,Text(group=="zh"?"中文":group=="mixed"?"中英混输":"合计",14,Ink,true),9);
                Add(grid,Text(hits+" / "+values["total"]),9);
                foreach(var k in new[]{"rule","qwen","student"})
                    Add(grid,Text((100.0*Convert.ToInt32(values[k])/Math.Max(1,hits)).ToString("F1")+"%",14,k=="student"?Jade:Ink,true),9);
            }
            Add(p,Text("准确率只计算正确句已在候选内的样本。混输主要是英文人名合成句，耗时仅包含候选评分。",12,Muted),10);
        }
        var options=Card(content);
        var pick=Add(options,new DockPanel());
        Right(pick,Btn("清空整句样本",()=>{
            if(Confirm("清空已收集的整句和编码？不影响词频、训练结果及其他训练样本。")){
                Query("DELETE FROM training_sentences");ShowPage(5);
            }
        }));
        var check=Toggle("collect_sentences","自动收集已上屏的整句",Save);
        check.VerticalAlignment=VerticalAlignment.Center;
        pick.Children.Add(check);
        var count=Add(options,Text("",14,Jade,true),7);
        Add(options,Text("只在本机保存整句和编码，最多 5,000 条。F10 私密输入、密码框、数字和原样上屏均跳过。",13,Muted),6);
        int seconds=0;
        void Refresh(){
            if(seconds++%4==0)count.Text="本机已收集 "+Count("training_sentences")+" 条    ·    新样本在下次训练时使用";
            if(training==null)return;
            if(training.HasExited){
                int exit=training.ExitCode;training.Dispose();training=null;
                ShowPage(5);status.Text=exit==0?"训练和评估已完成，现用模型未更改":"训练未完成，请检查本机训练环境。现有结果已保留。";return;
            }
            start.IsEnabled=false;start.Content="训练中…";progress.Visibility=Visibility.Visible;
            string file=Path.Combine(run,"progress.json");
            if(File.Exists(file)){
                try{var state=Json(file);progress.Value=Convert.ToDouble(state["percent"]);note.Text=state["stage"]+"    "+state["percent"]+"%";}catch(IOException){}
            }
        }
        tick=Refresh;Refresh();
    }
    void StartTraining(){
        if(training!=null&&!training.HasExited)return;
        string script=Path.Combine(Build,"..","train_student.py");
        string py=File.ReadAllText(Path.Combine(folder,"windows","model-python.txt")).Trim();
        if(!File.Exists(py)||!File.Exists(script)||!File.Exists(Path.Combine(Lab,"teacher.json")))
            throw new IOException("本机训练程序或蒸馏数据缺失，请检查项目的 build 目录。");
        run=Path.Combine(Lab,"run-"+DateTime.Now.ToString("yyyyMMdd-HHmmss-fffffff"));
        var info=new ProcessStartInfo(py,"-X utf8 \""+script+"\" --profile \""+DB+"\" --output \""+run+"\""){
            UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Path.GetDirectoryName(script)};
        training=Process.Start(info);ShowPage(5);
    }
}
