partial class Center {
    const string SQLite="winsqlite3.dll";
    [DllImport(SQLite)]static extern int sqlite3_open16([MarshalAs(UnmanagedType.LPWStr)]string file,out IntPtr db);
    [DllImport(SQLite)]static extern int sqlite3_close(IntPtr db);
    [DllImport(SQLite)]static extern int sqlite3_busy_timeout(IntPtr db,int ms);
    [DllImport(SQLite)]static extern int sqlite3_prepare16_v2(IntPtr db,[MarshalAs(UnmanagedType.LPWStr)]string sql,int len,out IntPtr stmt,IntPtr tail);
    [DllImport(SQLite)]static extern int sqlite3_bind_text16(IntPtr stmt,int i,[MarshalAs(UnmanagedType.LPWStr)]string text,int length,IntPtr cleanup);
    [DllImport(SQLite)]static extern int sqlite3_step(IntPtr stmt);
    [DllImport(SQLite)]static extern int sqlite3_column_count(IntPtr stmt);
    [DllImport(SQLite)]static extern IntPtr sqlite3_column_text16(IntPtr stmt,int i);
    [DllImport(SQLite)]static extern IntPtr sqlite3_errmsg16(IntPtr db);
    [DllImport(SQLite)]static extern int sqlite3_finalize(IntPtr stmt);
    List<string[]> Query(string sql,params string[] args)=>Execute(IntPtr.Zero,sql,args);
    List<string[]> Execute(IntPtr connection,string sql,params string[] args){
        var result=new List<string[]>();
        if(!File.Exists(DB))return result;
        IntPtr db=connection,stmt=IntPtr.Zero;
        try{
            if(db==IntPtr.Zero && sqlite3_open16(DB,out db)!=0)throw new IOException("无法打开本机学习库");
            sqlite3_busy_timeout(db,500);
            if(sqlite3_prepare16_v2(db,sql,-1,out stmt,IntPtr.Zero)!=0){
                var reason=Marshal.PtrToStringUni(sqlite3_errmsg16(db));
                if(connection==IntPtr.Zero && reason.StartsWith("no such table"))return result;
                throw new IOException(reason);
            }
            for(int i=0;i<args.Length;i++)
                if(sqlite3_bind_text16(stmt,i+1,args[i],-1,new IntPtr(-1))!=0)throw new IOException("查询参数错误");
            int rc;
            while((rc=sqlite3_step(stmt))==100){
                var r=new string[sqlite3_column_count(stmt)];
                for(int j=0;j<r.Length;j++)r[j]=Marshal.PtrToStringUni(sqlite3_column_text16(stmt,j))??"0";
                result.Add(r);
            }
            if(rc!=101)throw new IOException(Marshal.PtrToStringUni(sqlite3_errmsg16(db)));
        }finally{if(stmt!=IntPtr.Zero)sqlite3_finalize(stmt);if(connection==IntPtr.Zero && db!=IntPtr.Zero)sqlite3_close(db);}
        return result;
    }
    string Count(string table,string value="count(*)")=>Query("select "+value+" from "+table).FirstOrDefault()?[0]??"0";
    string Dict=>Path.Combine(Build,"dicts");
    IEnumerable<string> Tables()=>Directory.GetFiles(Dict,"*.tsv").Concat(Directory.GetFiles(Path.Combine(folder,"dicts"),"*.tsv"))
        .GroupBy(x=>Path.GetFileName(x),StringComparer.OrdinalIgnoreCase).Select(g=>g.First());
    static string Label(string id)=>id=="wubi86"?"五笔 86":id=="pinyin"?"拼音":id=="english"?"英语":id;
    static ListView List(Panel p,string names,double height,params int[] widths){
        var v=new GridView{AllowsColumnReorder=false};
        // Fixed-width columns need no resize gripper or temporary cursor file.
        var headers=new Style(typeof(GridViewColumnHeader));
        headers.Setters.Add(new Setter(Control.TemplateProperty,System.Windows.Markup.XamlReader.Parse(
            @"<ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' TargetType='GridViewColumnHeader'>
                <Border Background='{TemplateBinding Background}' Padding='6,0'><ContentPresenter VerticalAlignment='Center'/></Border>
              </ControlTemplate>")));
        v.ColumnHeaderContainerStyle=headers;
        int i=0;
        foreach(var s in names.Split(' ')){
            var header=new GridViewColumnHeader{Content=s,Background=Paint(Paper),BorderThickness=new Thickness(0),Foreground=Paint(Muted),Height=32};
            v.Columns.Add(new GridViewColumn{Header=header,Width=widths[i],DisplayMemberBinding=new System.Windows.Data.Binding("["+i+"]")});i++;
        }
        var l=Add(p,new ListView{View=v,Height=height,FontSize=14,Foreground=Paint(Ink),BorderThickness=new Thickness(0),SelectionMode=SelectionMode.Single},10);
        var style=new Style(typeof(ListViewItem));style.Setters.Add(new Setter(Control.HeightProperty,32.0));
        style.Setters.Add(new Setter(Control.VerticalContentAlignmentProperty,VerticalAlignment.Center));
        l.ItemContainerStyle=style;return l;
    }
    void Schemes(){
        var p=Card(content,"参与混输的方案");
        string file=Path.Combine(Dict,"schemes.disabled");
        var off=new HashSet<string>(File.Exists(file)?File.ReadAllLines(file):new string[0]);
        var table=List(p,"输入方案 方案ID 状态 大小",265,145,200,120,140);
        foreach(var path in Tables().OrderBy(x=>x)){
            string id=Path.GetFileNameWithoutExtension(path);
            table.Items.Add(new[]{Label(id),id,off.Contains(id)?"已停用":"已启用",(new FileInfo(path).Length/1024.0).ToString("N0")+" KiB"});
        }
        string Selected(){if(table.SelectedItem==null)throw new Exception("请先选择方案");return ((string[])table.SelectedItem)[1];}
        var actions=Add(p,Stack(true),8);
        Add(actions,Btn("启用或停用",()=>{
            string id=Selected();
            if(!off.Remove(id)){
                if(table.Items.Cast<string[]>().Count(x=>!off.Contains(x[1]))<=1)throw new Exception("请至少保留一个方案");
                off.Add(id);
            }
            Write(file,string.Join("\n",off)+"\n");ShowPage(2);
        }),0,8);
        Add(actions,Btn("导入词表",Import,true),0,8);
        Add(actions,Btn("导出词表",()=>{
            string id=Selected();
            var d=new Microsoft.Win32.SaveFileDialog{FileName=id+".tsv",Filter="伏羲词表|*.tsv"};
            if(d.ShowDialog()!=true)return;
            var source=Tables().First(x=>Path.GetFileNameWithoutExtension(x)==id);
            if(string.Equals(Path.GetFullPath(source),Path.GetFullPath(d.FileName),StringComparison.OrdinalIgnoreCase))return;
            WriteStream(d.FileName,true,stream=>{
                using(var input=File.OpenRead(source))input.CopyTo(stream);
            });
        }));
        Add(p,Text("支持伏羲 TSV 和 Rime 词表。更改后重新打开使用伏羲的应用即可生效。",13,Muted),16);
    }
    void Import(){
        var d=new Microsoft.Win32.OpenFileDialog{Filter="输入方案|*.tsv;*.dict.yaml"};
        if(d.ShowDialog()!=true)return;
        var form=Stack();form.Margin=new Thickness(18);
        var prompt=new Window{Owner=this,Title="输入方案 ID",Content=form,Width=430,Height=200,
            WindowStartupLocation=WindowStartupLocation.CenterOwner,ResizeMode=ResizeMode.NoResize};
        Add(form,Text("使用小写字母、数字、连字符或下划线，以字母开头。",13));
        var input=Add(form,Edit("",366),12);
        System.Windows.Automation.AutomationProperties.SetName(input,"方案 ID");
        var confirm=Add(form,Btn("导入",()=>prompt.DialogResult=true,true),12);confirm.IsDefault=true;
        if(prompt.ShowDialog()!=true)return;
        string id=input.Text.Trim().ToLowerInvariant();
        if(id=="")return;
        if(!Regex.IsMatch(id,"^[a-z][a-z0-9_-]{0,31}$")||id=="raw"||id=="literal")throw new Exception("方案 ID 不可用");
        string dest=Path.Combine(Dict,id+".tsv");
        if(Tables().Any(x=>Path.GetFileNameWithoutExtension(x).Equals(id,StringComparison.OrdinalIgnoreCase)))throw new Exception("已有同名词表");
        bool rime=d.FileName.EndsWith(".yaml",StringComparison.OrdinalIgnoreCase);
        WriteStaged(dest,false,output=>ConvertTable(File.ReadLines(d.FileName,Strict),rime,output));
        ShowPage(2);
    }
    static void ConvertTable(IEnumerable<string> lines,bool rime,TextWriter output){
        bool header=rime,any=false;
        int no=0;
        foreach(var line in lines){
            no++;
            if(header){header=line.Trim()!="...";continue;}
            if(string.IsNullOrWhiteSpace(line)||line.TrimStart().StartsWith("#"))continue;
            var a=line.Split('\t');
            if(a.Length<(rime?2:4))throw new Exception("请检查第 "+no+" 行");
            var word=a[rime?0:1];var code=rime?Regex.Replace(a[1],@"\s",""):a[0];
            var type=rime?"full":a[2];
            var weight=rime?(a.Length>2 && a[2].Length>0?a[2].TrimEnd('%'):"1"):a[3];
            if(!Regex.IsMatch(code,"^[A-Za-z0-9\x60]+$") || word.Length==0 || type.Length==0 ||
               !double.TryParse(weight,NumberStyles.Float,CultureInfo.InvariantCulture,out var num)||
               double.IsNaN(num)||double.IsInfinity(num)||(rime&&num<0))throw new Exception("请检查第 "+no+" 行");
            output.Write(string.Format(CultureInfo.InvariantCulture,"{0}\t{1}\t{2}\t{3:G8}\n",code,word,type,rime?Math.Log(1+num)-4.6:num));
            any=true;
        }
        if(!any)throw new Exception("词表没有可导入的内容");
    }
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)]static extern bool WaitNamedPipe(string name,int ms);
    // Written by the UI thread, observed by the dictionary scan worker.
    volatile int lookupRevision;
    void Learning(){
        var p=Card(content);var settings=Add(p,Stack(true));
        Add(settings,Btn("双端同步",()=>ShowPage(5),true),0,22);
        Add(settings,Text("词频、自造词和手动优先级    ·    F10 暂停本机学习",13,Muted));
        Tiles(content,"选词累计",Count("choices","sum(count)"),"不同选词",Count("choices"),"自造词",Count("phrases"),"优先级",Count("priorities"));
        var query=Card(content);var tools=Add(query,Stack(true));
        var field=Add(tools,Edit("",155),0,8);field.ToolTip="文字或编码";
        System.Windows.Automation.AutomationProperties.SetName(field,"查询词库，输入文字或编码");
        var only=new CheckBox{Content="只看自造词",VerticalAlignment=VerticalAlignment.Center};
        var table=List(query,"词条 编码 方案 选词 组合 优先级",220,145,164,114,70,70,80);
        async void Lookup(){
            int rev=++lookupRevision;
            string term=field.Text.Trim();bool custom=only.IsChecked==true;
            try{
                table.Items.Clear();
                string condition=custom?"FROM phrases p LEFT JOIN choices c USING(scheme,code,text)":
                    "FROM choices c LEFT JOIN phrases p USING(scheme,code,text)";
                string alias=custom?"p":"c";
                var rows=Query("SELECT "+alias+".text,"+alias+".code,"+alias+".scheme,coalesce(c.count,0),coalesce(p.count,0) "+condition+
                    " WHERE ?1='' OR instr("+alias+".text,?1)>0 OR instr("+alias+".code,?1)>0 ORDER BY "+alias+".count DESC LIMIT 200",term);
                if(term!=""&&!custom){
                    rows.AddRange(Query("SELECT p.text,p.code,p.scheme,0,p.count FROM phrases p WHERE (p.text=?1 OR p.code=?1) AND NOT EXISTS (SELECT 1 FROM choices c WHERE c.text=p.text AND c.code=p.code AND c.scheme=p.scheme) LIMIT 100",term));
                    var extra=await System.Threading.Tasks.Task.Run(()=>{
                        var matches=new List<string[]>();
                        foreach(var f in Tables())foreach(var l in File.ReadLines(f)){
                            if(rev!=lookupRevision)return matches;
                            if(l.IndexOf(term,StringComparison.OrdinalIgnoreCase)<0)continue;
                            var a=l.Split('\t');
                            if(a.Length==4&&(a[0].Equals(term,StringComparison.OrdinalIgnoreCase)||a[1]==term))
                                matches.Add(new[]{a[1],a[0],Path.GetFileNameWithoutExtension(f),"0","0",a[3]});
                            if(matches.Count>=150)return matches;
                        }
                        return matches;
                    });
                    if(rev!=lookupRevision||current!=3)return;
                    foreach(var e in extra){var found=rows.FindIndex(x=>x.Take(3).SequenceEqual(e.Take(3)));
                        if(found<0)rows.Add(e);else{e[3]=rows[found][3];e[4]=rows[found][4];rows[found]=e;}}
                }
                var prefs=Query("SELECT text,code,scheme,level FROM priorities WHERE ?1='' OR instr(text,?1)>0 OR instr(code,?1)>0",term);
                var levels=prefs.ToDictionary(a=>string.Join("\t",a.Take(3)),a=>a[3]);
                if(!custom)foreach(var a in prefs.Take(200))
                    if(!rows.Any(x=>x.Take(3).SequenceEqual(a.Take(3))))rows.Add(new[]{a[0],a[1],a[2],"0","0"});
                foreach(var a in rows){
                    levels.TryGetValue(string.Join("\t",a.Take(3)),out var level);
                    table.Items.Add(new[]{a[0],a[1],Label(a[2]),a[3],a[4],level=="100"?"置顶":level??"—",a[2]});
                }
            }catch(Exception ex){if(rev==lookupRevision)status.Text=ex.Message;}
        }
        Add(tools,Btn("查询词库",Lookup,true),0,14);Add(tools,only,0,14);
        only.Click+=(s,e)=>Lookup();field.KeyDown+=(s,e)=>{if(e.Key==Key.Enter)Lookup();};
        var edit=Add(query,Stack(true),8);
        foreach(var act in new[]{"提高","降低","置顶","还原","忘记"}){
            Add(edit,Btn(act,()=>{
                var row=table.SelectedItem as string[];
                if(row==null){status.Text="请先选择词条";return;}
                if(act=="忘记"&&!Confirm("忘记「"+row[0]+"」的词频、自造词和优先级？"))return;
                Adjust(row[6],row[1],row[0],act); Lookup();
            }),0,8);
        }
        Add(tools,Btn("刷新",()=>ShowPage(3)));Lookup();
    }
    bool Confirm(string msg)=>MessageBox.Show(this,msg,Caption,MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)==MessageBoxResult.Yes;
}
