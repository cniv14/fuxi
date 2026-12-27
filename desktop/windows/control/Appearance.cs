partial class Center {
    static readonly string[] keys="background menu_background foreground selection accent wubi_color pinyin_color english_color literal_color".Split(' ');
    static readonly string[] labels="整句背景 菜单背景 菜单文字 选中底色 强调色 五笔 拼音 英语 原文".Split(' ');
    static readonly Tuple<string,string,int,int>[] sizes={
        Tuple.Create("code_size","编码字号",8,40),Tuple.Create("text_size","整句字号",10,60),
        Tuple.Create("menu_size","候选字号",8,40),Tuple.Create("menu_rows","每页候选数",3,12),
        Tuple.Create("gap","词组间距",0,60),Tuple.Create("radius","圆角",0,40)};
    static readonly string[] themes={
        "潮汐 152934 192f3b eff7fa 254955 60e1c7 efc486 72e4ce 9abdff a9bfca",
        "玉兰 fffdf7 fffefb 352d26 f8ead9 9b501b 8c491a 147262 4967a6 74665d",
        "松间 eff8f0 f7fcf7 162f2b d9ede1 08765d 80510d 126b58 33589d 546f66",
        "樱雪 fff6f8 fffafb 482a3b f9e0ea a82a60 944d16 ac3363 5650a6 846374",
        "暮紫 28253e 302d49 f9f5ff 494265 dac1ff ffce9d b8e7df aec5ff c2b9d7",
        "墨绿 1e1e20 262629 f5f5f5 345c56 6ec8aa f0b060 6edcb4 82aaff c6c6c6",
        "白瓷 f8f7f3 ffffff 233038 d9ece6 008064 92500b 00705b 2d53a3 526372",
        "靛蓝 181b2a 22263b f3f5fc 3b4974 91a6ee a0deca a2b9fa d0d8ec c6c6c6"};
    // Mirror UiConfig for keys missing from older ui.ini files. Only Save writes to disk.
    static void RepairAppearance(Dictionary<string,string> values){
        var fallback=themes[5].Split(' ');
        for(int i=0;i<keys.Length;i++){
            if(!values.TryGetValue(keys[i],out var color)||!Regex.IsMatch(color,"^#[0-9A-Fa-f]{6}$"))
                values[keys[i]]="#"+fallback[i+1];
        }
        foreach(var key in new[]{"text_font","menu_font","code_font"}){
            if(!values.TryGetValue(key,out var font)||string.IsNullOrWhiteSpace(font))
                values[key]=key=="code_font"?"Consolas":"Microsoft YaHei UI";
        }
        var defaults=new[]{12,22,20,8,16,12};
        for(int i=0;i<sizes.Length;i++){
            var item=sizes[i];
            if(!values.TryGetValue(item.Item1,out var raw)||!int.TryParse(raw,out var n)||n<item.Item3||n>item.Item4)
                values[item.Item1]=defaults[i].ToString(CultureInfo.InvariantCulture);
        }
        if(!values.TryGetValue("english_case",out var mode)||!int.TryParse(mode,out var code))code=0;
        values["english_case"]=Math.Min(4,Math.Max(0,code)).ToString(CultureInfo.InvariantCulture);
    }
    int demo;
    void Preview(){
        var c=Card(content);var header=Add(c,new DockPanel());
        Right(header,Btn("切换示例",()=>{demo=(demo+1)%3;ShowPage(current);}));
        header.Children.Add(Text("候选预览",16,Ink,true));
        var words=new[]{"我 最 喜欢 的 水果 是 苹果","你好 Python 写 代码","就是 苹果"}[demo].Split(' ');
        var codes=new[]{"q jb fkcq r iijs j pingguo","wqvb Python xie daima","yij pingguo"}[demo].Split(' ');
        var box=Stack();
        var row=Add(box,Stack(true));
        int.TryParse(Get("gap"),out int gap);
        int.TryParse(Get("radius"),out int radius);
        int Size(string k,int v)=>int.TryParse(Get(k),out var size)?Math.Max(8,Math.Min(60,size)):v;
        for(int i=0;i<words.Length;i++){
            var segment=Stack();
            var color=Get(Get("color_text")!="1"?"foreground":codes[i]=="Python"?"english_color":codes[i].Length>4||codes[i]=="xie"?"pinyin_color":"wubi_color");
            if(Get("show_code")=="1")Add(segment,Text(codes[i]+(i==words.Length-1?"│":""),Size("code_size",15),Get("accent"))).FontFamily=new FontFamily(Get("code_font"));
            Add(segment,Text(words[i],Size("text_size",22),color,i==words.Length-1)).FontFamily=new FontFamily(Get("text_font"));
            Add(row,Box(segment,i==words.Length-1?Get("selection"):Get("background"),4,6),0,Math.Max(0,Math.Min(gap,60)));
        }
        var bg=Add(c,Box(box,Get("background"),12,Math.Min(40,Math.Max(radius,0))),10);
        bg.HorizontalAlignment=HorizontalAlignment.Left;
        var menu=Stack(true);
        string[] items=demo==1?new[]{"代码","代号","代表"}:new[]{"苹果","平果","萍果"};
        for(int i=0;i<3;i++){
            var unit=Stack(true);
            Add(unit,Text(items[i],Size("menu_size",20),Get("foreground"))).FontFamily=new FontFamily(Get("menu_font"));
            if(Get("show_tips")=="1")Add(unit,Text("  "+codes.Last(),13,Get("accent")));
            Add(menu,Box(unit,i==0?Get("selection"):Get("menu_background"),6,6),0,8);
        }
        Add(c,Box(menu,Get("menu_background"),6),4).HorizontalAlignment=HorizontalAlignment.Left;
    }
    void Appearance(){
        var a=Card(content,"主题配色");
        var grid=Add(a,new UniformGrid{Columns=4},3);
        foreach(string theme in themes){
            var t=theme.Split(' ');
            var tile=Stack(true);
            Add(tile,Box(Text("Aa",15,"#"+t[3],true),"#"+t[4],6,6),0,10);
            bool selected=keys.Select(k=>Get(k).ToLowerInvariant()).SequenceEqual(t.Skip(1).Select(x=>"#"+x));
            Add(tile,Text(t[0]+(selected?"  ✓":""),15,"#"+t[3],true));
            var btn=Add(grid,Btn(tile,()=>{for(int i=0;i<keys.Length;i++)Set(keys[i],"#"+t[i+1]);AppearanceAgain();}),9,8);
            System.Windows.Automation.AutomationProperties.SetName(btn,t[0]+(selected?"，已选中":""));
            btn.Background=Paint("#"+t[2]);btn.Height=61;
            btn.HorizontalContentAlignment=HorizontalAlignment.Left;
        }
        var opts=Add(a,Stack(true),18);
        foreach(var pair in new[]{"show_code 显示整句编码","show_tips 显示候选编码","color_text 按输入方案着色"}){
            var parts=pair.Split(' ');Add(opts,Toggle(parts[0],parts[1],AppearanceAgain),0,28);
        }
        Preview();
    }
    void AppearanceAgain()=>ShowPage(0);
    void LayoutPage(){
        var c=Card(content,"尺寸与间距");
        var grid=Add(c,new UniformGrid{Columns=3});
        foreach(var item in sizes){
            var row=Add(grid,Stack(true),10);
            Add(row,Text(item.Item2)).Width=90;
            var entry=Add(row,Edit(Get(item.Item1),65));entry.ToolTip=item.Item3+" – "+item.Item4;
            System.Windows.Automation.AutomationProperties.SetName(entry,item.Item2);
            entry.TextChanged+=(s,e)=>Set(item.Item1,entry.Text);
        }
        var fonts=Add(c,new UniformGrid{Columns=3},14);
        var names=Fonts.SystemFontFamilies.Select(f=>f.Source).OrderBy(n=>n).ToList();
        foreach(var field in new[]{"code_font 编码字体","text_font 整句字体","menu_font 候选字体"}){
            var k=field.Split(' ');var col=Add(fonts,Stack(),0,10);Add(col,Text(k[1],13,Muted));
            var combo=Add(col,new ComboBox{ItemsSource=names,SelectedItem=Get(k[0]),Padding=new Thickness(6),MaxDropDownHeight=280},5);
            System.Windows.Automation.AutomationProperties.SetName(combo,k[1]);
            combo.SelectionChanged+=(s,e)=>{if(combo.SelectedItem!=null)Set(k[0],combo.SelectedItem.ToString());};
        }
        var colors=Add(c,new UniformGrid{Columns=5},5);
        for(int i=0;i<keys.Length;i++){
            string k=keys[i];
            var inner=Stack(true);Add(inner,Box(Text("   "),Get(k),4,5),0,7);Add(inner,Text(labels[i],13));
            Add(colors,Btn(inner,()=>{
                using(var dialog=new System.Windows.Forms.ColorDialog{FullOpen=true,Color=System.Drawing.ColorTranslator.FromHtml(Get(k))}){
                    if(dialog.ShowDialog()==System.Windows.Forms.DialogResult.OK){
                        var v=dialog.Color;Set(k,$"#{v.R:X2}{v.G:X2}{v.B:X2}");ShowPage(1);
                    }
                }
            }),8,7);
        }
        Add(colors,Btn("更新预览",()=>ShowPage(1),true),8,7);
        Preview();
    }
}
