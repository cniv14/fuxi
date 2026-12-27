partial class Center {
    DateTime anchor=DateTime.Today;
    int period=0,metric=0;
    void Statistics(){
        var today=DateTime.Today;
        var date=anchor;
        if(period==1)date=date.AddDays(-((int)date.DayOfWeek+6)%7);
        if(period==2)date=new DateTime(date.Year,date.Month,1);
        if(period==3)date=new DateTime(date.Year,1,1);
        if(period==4)date=new DateTime(1900,1,1);
        DateTime At(int n)=>period==4?date.AddYears(n):period==3?date.AddMonths(n):period==0?date.AddHours(n):date.AddDays(n);
        var stop=period==4?today.AddDays(1):period==3?date.AddYears(1):period==2?date.AddMonths(1):date.AddDays(period==0?1:7);
        string iso(DateTime dt)=>dt.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture);
        string from=iso(date),to=iso(stop);
        var bar=Add(content,Stack(true),10);
        string[] periods={"日","周","月","年","全部"};
        for(int i=0;i<periods.Length;i++){
            int k=i;Add(bar,Btn(periods[k],()=>{period=k;ShowPage(4);},k==period),0,5);
        }
        Add(bar,Btn("今天",()=>{period=0;anchor=DateTime.Today;ShowPage(4);}),0,10);
        Add(bar,Btn("‹",()=>{anchor=date.AddDays(-1);ShowPage(4);})).IsEnabled=period!=4;
        var dates=Add(bar,Text(new[]{from,from+" – "+stop.AddDays(-1).ToString("MM-dd"),date.ToString("yyyy 年 MM 月"),date.Year+" 年","全部记录"}[period],13,Ink,true));
        dates.Width=155;dates.TextAlignment=TextAlignment.Center;
        Add(bar,Btn("›",()=>{anchor=stop;ShowPage(4);}),0,10).IsEnabled=stop<=today;
        Add(bar,Btn("刷新",()=>ShowPage(4)));
        var rows=Query("SELECT day,hour,chars,codes,commits,ms,timed_chars,edits FROM typing_hours WHERE day>=?1 AND day<?2 ORDER BY day",from,to);
        if(period==4)date=new DateTime(rows.Count==0?today.Year:int.Parse(rows[0][0].Substring(0,4)),1,1);
        int n=new[]{24,7,DateTime.DaysInMonth(date.Year,date.Month),12,today.Year-date.Year+1}[period];
        var sums=new long[8];var counts=new long[n,8];
        foreach(var r in rows){
            var d=DateTime.ParseExact(r[0],"yyyy-MM-dd",CultureInfo.InvariantCulture);
            int i=new[]{int.Parse(r[1]),(d-date).Days,d.Day-1,d.Month-1,d.Year-date.Year}[period];
            for(int j=2;j<8;j++){long v=long.Parse(r[j]);sums[j]+=v;counts[i,j]+=v;}
        }
        var time=TimeSpan.FromMilliseconds(sums[5]);
        Tiles(content,"上屏汉字",sums[2].ToString("N0")+" 字","平均码长",sums[2]==0?"—":(1.0*sums[3]/sums[2]).ToString("F2")+" 码/字",
            "活跃字速",sums[5]==0?"—":(60000.0*sums[6]/sums[5]).ToString("F1")+" 字/分",
            "有效输入时间",time.TotalHours>=1?(int)time.TotalHours+" 时 "+time.Minutes+" 分":time.Minutes+" 分 "+time.Seconds+" 秒");
        var c=Card(content);var top=Add(c,new DockPanel());
        Right(top,Text($"{rows.Select(x=>x[0]).Distinct().Count()} 天活跃    {sums[4]:N0} 次上屏    {sums[3]:N0} 码    {sums[7]:N0} 次回删",13,Muted));
        var m=new ComboBox{ItemsSource=new[]{"上屏汉字","活跃字速","平均码长"},SelectedIndex=metric,Width=113,Padding=new Thickness(7),HorizontalAlignment=HorizontalAlignment.Left};
        System.Windows.Automation.AutomationProperties.SetName(m,"统计指标");
        top.Children.Add(m);m.SelectionChanged+=(s,e)=>{metric=m.SelectedIndex;ShowPage(4);};
        var chart=Add(c,new UniformGrid{Columns=n,Rows=1,Height=121},8);
        var values=Enumerable.Range(0,n).Select(i=>metric==0?counts[i,2]:metric==1?60000.0*counts[i,6]/Math.Max(1,counts[i,5]):1.0*counts[i,3]/Math.Max(1,counts[i,2])).ToArray();
        var peak=values.Max();
        if(peak==0){
            chart.Columns=1;var no=Add(chart,Text("这个时段还没有输入记录",14,Muted));no.TextAlignment=TextAlignment.Center;
        }else for(int i=0;i<n;i++){
            var d=At(i);double v=values[i];var stack=Stack();stack.VerticalAlignment=VerticalAlignment.Bottom;
            string label=period==4?d.Year.ToString():period==3?d.Month+"月":period==2?(i%2==0?d.Day.ToString():""):period==1?d.ToString("MM/dd ddd"):(i%2==0?i+"时":"");
            var val=v.ToString(metric==0?"N0":metric==1?"F1":"F2");
            if(v>0 && n<=12)Add(stack,Text(val,11,Jade,true)).TextAlignment=TextAlignment.Center;
            var line=Add(stack,Box(null,v==peak?Jade:v==0?"#D8E5E4":"#6BC6B4",0,3),3);
            line.MaxWidth=46;line.Margin=new Thickness(4,3,4,3);line.Height=Math.Max(2,79*v/peak);
            var day=Add(stack,Text(label,11,Muted));day.TextAlignment=TextAlignment.Center;day.Height=19;
            var target=Add(chart,Box(stack,White,0));
            target.ToolTip=d.ToString(period==0?"MM/dd HH时":period==4?"yyyy年":period==3?"yyyy/MM":"MM/dd")+"   "+val+new[]{" 字"," 字/分"," 码/字"}[metric];
            if(period!=0&&d<=today){target.Cursor=Cursors.Hand;target.MouseLeftButtonUp+=(s,e)=>{anchor=d;period=period>=3?period-1:0;ShowPage(4);};}
        }
        var grid=Add(content,new UniformGrid{Columns=3},2);
        foreach(var name in new[]{"char","word","scheme"}){
            var block=Card(grid,name=="char"?"常用字":name=="word"?"常用词":"输入方案");
            block.Parent.SetValue(FrameworkElement.MarginProperty,new Thickness(0,10,7,0));
            var table=List(block,name=="scheme"?"排名 方案 字数":"排名 内容 次数",140,47,94,65);
            int rank=0;
            foreach(var r in Query("SELECT term,sum(count) AS n FROM typing_terms WHERE day>=?1 AND day<?2 AND kind=?3 GROUP BY term ORDER BY n DESC,term LIMIT 100",from,to,name))
                table.Items.Add(new[]{(++rank).ToString(),name=="scheme"?Label(r[0]):r[0],r[1]});
        }
        var foot=Add(content,new DockPanel(),9);
        Right(foot,Btn("清空打字统计",()=>{
            if(!Confirm("清空所有日期的打字统计？词频、自造词和训练样本会保留。"))return;
            ClearStats();ShowPage(4);
        }));
        foot.Children.Add(Text("按最终编码计码长，字速忽略超过 5 秒的停顿。点击柱形图可查看明细。",12,Muted));
        int elapsed=0;
        tick=()=>{if(++elapsed==10 && !m.IsDropDownOpen){if(anchor==today)anchor=DateTime.Today;ShowPage(4);}else if(elapsed>=10)elapsed=0;};
    }
    [DllImport(SQLite)] static extern int sqlite3_exec(IntPtr db,[MarshalAs(UnmanagedType.LPStr)]string sql,IntPtr cb,IntPtr arg,IntPtr errmsg);
    void ClearStats(){
        if(!File.Exists(DB))return;
        int rc=sqlite3_open16(DB,out var db);
        try{
            if(rc!=0||sqlite3_exec(db,"BEGIN IMMEDIATE; DELETE FROM typing_hours; DELETE FROM typing_terms; COMMIT;",IntPtr.Zero,IntPtr.Zero,IntPtr.Zero)!=0)
                throw new IOException("统计库暂时不可写，请稍后再试");
        }finally{if(db!=IntPtr.Zero)sqlite3_close(db);}
    }
}
