using System;
using System.IO;
using System.Text;
using System.Linq;
using System.Reflection;
using System.Diagnostics;
using System.Collections.Generic;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using System.Text.RegularExpressions;
using Path=System.IO.Path;
[assembly: AssemblyTitle("伏羲配置中心")]
[assembly: AssemblyProduct("伏羲输入法")]
[assembly: AssemblyCompany("Fuxi")]
[assembly: AssemblyVersion("0.2.23.0")]
[assembly: AssemblyFileVersion("0.2.23.0")]

partial class Center : Window {
    const string Caption="伏羲  ·  配置中心  α23";
    const string Ink="#17313D", Jade="#007A68", Soft="#E9F4F1", Muted="#536D77", Paper="#F2F6F7", White="#FFFFFF";
    static string ServiceDirectory(){
        var path=AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\');
        if(File.Exists(Path.Combine(path,"FuxiTextService.dll")))return path;
        const string key=@"HKEY_CURRENT_USER\Software\Classes\CLSID\{7B1D0D44-C482-47C1-B602-43806E1C5519}\InprocServer32";
        var service=Microsoft.Win32.Registry.GetValue(key,"",null) as string;
        if(!File.Exists(service))throw new IOException("找不到当前用户的伏羲输入服务。");
        return Path.GetDirectoryName(service);
    }
    readonly string folder=ServiceDirectory();
#if UI_TEST
    string Build => Path.Combine(Path.GetTempPath(),"FuxiCheck-"+Process.GetCurrentProcess().Id);
#else
    string Build => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Fuxi");
#endif
    string DB => Path.Combine(Build,"profile.sqlite3");
    string Lab => Path.Combine(Build,"distill");
    string Ini => Path.Combine(Build,"ui.ini");
    readonly string[] pages={"主题外观","字体与布局","输入方案","词频与学习","打字统计","双端同步","模型推理","英文设置"};
    readonly string[] icons={"\uE790","\uE8D2","\uE765","\uE8F1","\uE9D2","\uE9D9","\uE950","\uE774"};
    readonly Button[] nav=new Button[8];
    readonly TextBlock title=Text("",24,Ink,true), status=Text("",12,Muted);
    readonly StackPanel content=Stack();
    readonly ScrollViewer scroll=new ScrollViewer{VerticalScrollBarVisibility=ScrollBarVisibility.Auto};
    Dictionary<string,string> config=new Dictionary<string,string>();
    readonly UTF8Encoding utf8=new UTF8Encoding(false);
    int current;
    bool changed;
    Action tick;
    Button save,undo;
    static Brush Paint(string color)=>(Brush)new BrushConverter().ConvertFromString(color);
    static TextBlock Text(string s,double size=14,string color=Ink,bool bold=false) =>
        new TextBlock{Text=s,Foreground=Paint(color),FontSize=size,FontWeight=bold?FontWeights.SemiBold:FontWeights.Normal,
            VerticalAlignment=VerticalAlignment.Center, TextWrapping=TextWrapping.Wrap};
    static StackPanel Stack(bool row=false)=>new StackPanel{Orientation=row?Orientation.Horizontal:Orientation.Vertical};
    static T Add<T>(Panel p,T element,double top=0,double right=0) where T:FrameworkElement {
        element.Margin=new Thickness(0,top,right,0);p.Children.Add(element);return element;
    }
    static Border Box(UIElement child,string bg=White,double pad=16,double radius=10) =>
        new Border{Background=Paint(bg),CornerRadius=new CornerRadius(radius),Padding=new Thickness(pad),Child=child};
    static readonly ControlTemplate ButtonStyle=(ControlTemplate)XamlReader.Parse(
        @"<ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' TargetType='Button'>
        <Border Name='box' Padding='{TemplateBinding Padding}' Background='{TemplateBinding Background}' CornerRadius='7'>
        <ContentPresenter VerticalAlignment='Center' HorizontalAlignment='{TemplateBinding HorizontalContentAlignment}'/></Border>
        <ControlTemplate.Triggers><Trigger Property='IsMouseOver' Value='True'><Setter TargetName='box' Property='Opacity' Value='.78'/></Trigger>
        <Trigger Property='IsPressed' Value='True'><Setter TargetName='box' Property='Opacity' Value='.55'/></Trigger>
        <Trigger Property='IsEnabled' Value='False'><Setter TargetName='box' Property='Opacity' Value='.48'/></Trigger></ControlTemplate.Triggers></ControlTemplate>");
    static Button Btn(object label,Action act,bool primary=false){
        var b=new Button{Content=label,Background=Paint(primary?Jade:Soft),Foreground=Paint(primary?White:Jade),
            FontSize=14,FontWeight=FontWeights.SemiBold,Padding=new Thickness(15,9,15,9),Cursor=Cursors.Hand,
            HorizontalContentAlignment=HorizontalAlignment.Center,Template=ButtonStyle};
        b.Click+=(s,e)=>act();return b;
    }
    static void Right(DockPanel p,FrameworkElement v){DockPanel.SetDock(v,Dock.Right);p.Children.Add(v);}
    static StackPanel Card(Panel parent,string heading=null){
        var body=Stack();Add(parent,Box(body),12);
        if(heading!=null)Add(body,Text(heading,16,Ink,true));
        return body;
    }
    static void Tiles(Panel p,params string[] pairs){
        var grid=Add(p,new UniformGrid{Rows=1},12);
        for(int i=0;i<pairs.Length;i+=2){
            var block=Stack();
            Add(block,Text(pairs[i],12,i==0?"#C2EEE4":Muted));
            Add(block,Text(pairs[i+1],21,i==0?White:Ink,true),6);
            Add(grid,Box(block,i==0?Jade:White,14),0,i==pairs.Length-2?0:9);
        }
    }
    static TextBox Edit(string value,int width){
        return new TextBox{Text=value,Width=width,FontSize=14,VerticalContentAlignment=VerticalAlignment.Center,
            BorderBrush=Paint("#D7E3E5"),Padding=new Thickness(8,5,8,5),MaxLength=100};
    }
    string Get(string key,string fallback="0")=>config.TryGetValue(key,out var v)?v:fallback;
    void Set(string k,string v){config[k]=v;changed=true;status.Text="有未保存的设置    ·    Ctrl + S 保存";}
    CheckBox Toggle(string key,string label,Action extra=null){
        var c=new CheckBox{Content=label,IsChecked=Get(key)=="1",VerticalContentAlignment=VerticalAlignment.Center,Foreground=Paint(Ink),FontSize=14,Cursor=Cursors.Hand};
        c.Click+=(s,e)=>{Set(key,c.IsChecked==true?"1":"0");extra?.Invoke();};return c;
    }
    void Read(){
        config.Clear();
        foreach(var line in File.ReadAllLines(Ini,Encoding.UTF8)){
            int i=line.IndexOf('=');if(i>0)config[line.Substring(0,i).Trim()]=line.Substring(i+1).Trim();
        }
        if(!config.ContainsKey("model_gpu"))config["model_gpu"]="1";
        if(!config.ContainsKey("student_version"))config["student_version"]="";
        RepairAppearance(config);
        changed=false;
    }
    void Write(string file,string value)=>WriteStaged(file,true,output=>output.Write(value));
    void WriteStaged(string file,bool replace,Action<TextWriter> emit){
        WriteStream(file,replace,stream=>{
            using(var output=new StreamWriter(stream,utf8,16384,true))emit(output);
        });
    }
    static void WriteStream(string file,bool replace,Action<Stream> emit){
        string tmp=file+"."+Guid.NewGuid().ToString("N")+".tmp";
        bool created=false;
        try{
            using(var stream=new FileStream(tmp,FileMode.CreateNew,FileAccess.Write,FileShare.None)){
                created=true;
                emit(stream);
            }
            if(replace&&File.Exists(file))File.Replace(tmp,file,null);else File.Move(tmp,file);
            created=false;
        }finally{
            if(created)try{File.Delete(tmp);}catch(IOException){}catch(UnauthorizedAccessException){}
        }
    }
    static int Number(string s,int min,int max){
        if(!int.TryParse(s,out var n)||n<min||n>max)throw new ArgumentException("请输入 "+min+" 到 "+max+" 之间的整数");
        return n;
    }
    void Save(){
        foreach(var a in sizes)Number(Get(a.Item1),a.Item3,a.Item4);
        Number(Get("model_release_seconds","60"),0,3600);
        if(Get("student_version")!=""&&!File.Exists(Path.Combine(Lab,Get("student_version"),"student.npz")))throw new IOException("请在「模型推理」重新选择可用模型。");
        Write(Ini,string.Join("\r\n",config.Select(v=>v.Key+"="+v.Value))+"\r\n");
        changed=false;status.Text="设置已保存    ·    下次开始输入时生效";
        string host=Path.Combine(folder,"FuxiModelHost.exe");
        if(Get("model_enabled")=="1" && File.Exists(host) && Process.GetProcessesByName("FuxiModelHost").Length==0)
            Process.Start(new ProcessStartInfo(host){UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=folder});
    }
    void ShowPage(int i){
        lookupRevision++;
        current=i;tick=null;
        for(int j=0;j<nav.Length;j++){
            if(nav[j]==null)continue;
            nav[j].Background=Paint(i==j?"#21515A":"#142F3B");
            nav[j].Foreground=Paint(i==j?"#94F3DA":"#C8DCE3");
        }
        title.Text=pages[i];
        save.Visibility=undo.Visibility=i==4?Visibility.Collapsed:Visibility.Visible;
        status.Text=changed?"有未保存的设置    ·    Ctrl + S 保存":"仅保存在本机";
        content.Children.Clear();scroll.ScrollToHome();
        switch(i){
            case 0:Appearance();break;case 1:LayoutPage();break;case 2:Schemes();break;
            case 3:Learning();break;case 4:Statistics();break;case 5:SyncPage();break;break;case 7:English();break;
        }
    }
    Center(int initial){
        Title=Caption;FontFamily=new FontFamily("Microsoft YaHei UI");FontSize=14;
        Width=Math.Min(1110,SystemParameters.WorkArea.Width); Height=Math.Min(755,SystemParameters.WorkArea.Height);
        MinWidth=Math.Min(980,Width);MinHeight=Math.Min(655,Height);
        WindowStartupLocation=WindowStartupLocation.CenterScreen;Background=Paint(Paper);
        Icon=BitmapFrame.Create(new Uri(Path.Combine(folder,"houtian.ico")));
        Directory.CreateDirectory(Build);
        Directory.CreateDirectory(Dict);
        if(!File.Exists(Ini))File.Copy(Path.Combine(folder,"ui.ini"),Ini);
        Read();
        var root=new DockPanel();Content=root;
        var sidebar=new DockPanel{Width=191,Background=Paint("#142F3B")};root.Children.Add(sidebar);
        var foot=Stack();DockPanel.SetDock(foot,Dock.Bottom);sidebar.Children.Add(foot);foot.Margin=new Thickness(22,8,5,22);
        Add(foot,Text("轻按 Shift 切换",12,"#9AB4BE"));
        foreach(var mode in new[]{"xiantian","houtian"}){
            var r=Add(foot,Stack(true),12);
            Add(r,new Image{Source=new BitmapImage(new Uri(Path.Combine(folder,mode+"-40.png"))),Width=21},0,10);
            Add(r,Text(mode=="xiantian"?"先天    半角符号":"后天    全角符号",13,"#DCF0F1"));
        }
        Add(foot,Text("FUXI    /    α23",11,"#93ABB6",true),22);
        var links=Stack();links.Margin=new Thickness(12,24,12,0);sidebar.Children.Add(links);
        var brand=Add(links,Stack(true),0);brand.Margin=new Thickness(10,0,0,24);
        Add(brand,new Image{Source=Icon,Width=39,Height=39},0,12);Add(brand,Text("伏羲",23,White,true));
        foreach(int i in new[]{0,1,2,7,3,4,5}){
            int idx=i;
            var row=Stack(true);
            Add(row,new TextBlock{Text=icons[i],FontFamily=new FontFamily("Segoe MDL2 Assets"),FontSize=17,VerticalAlignment=VerticalAlignment.Center},0,13);
            Add(row,new TextBlock{Text=pages[i],FontSize=15});
            nav[i]=Add(links,Btn(row,()=>ShowPage(idx)),4);nav[i].Height=47;nav[i].HorizontalContentAlignment=HorizontalAlignment.Left;
            System.Windows.Automation.AutomationProperties.SetName(nav[i],pages[i]);
        }
        var body=new DockPanel{Margin=new Thickness(26,18,22,14)};root.Children.Add(body);
        var head=new DockPanel{Height=42,Margin=new Thickness(0,0,4,5)};DockPanel.SetDock(head,Dock.Top);body.Children.Add(head);
        Right(head,save=Btn("保存设置",Save,true));
        Right(head,undo=Btn("撤销更改",()=>{Read();ShowPage(current);}));undo.Margin=new Thickness(0,0,10,0);
        head.Children.Add(title);
        DockPanel.SetDock(status,Dock.Bottom);body.Children.Add(status);status.Margin=new Thickness(0,10,0,0);
        scroll.Content=content;content.Margin=new Thickness(0,0,5,0);body.Children.Add(scroll);
        PreviewKeyDown+=(s,e)=>{if(e.Key==Key.S && Keyboard.Modifiers==ModifierKeys.Control){e.Handled=true;Save();}};
        Closed+=(s,e)=>lookupRevision++;
        Closing+=(s,e)=>{if(changed){
            var choice=MessageBox.Show(this,"保存当前更改吗？",Caption,MessageBoxButton.YesNoCancel);
            e.Cancel=choice==MessageBoxResult.Cancel;
            if(choice==MessageBoxResult.Yes){e.Cancel=true;Save();e.Cancel=false;}
        }};
        var timer=new DispatcherTimer{Interval=TimeSpan.FromSeconds(1)};
        timer.Tick+=(s,e)=>tick?.Invoke();timer.Start();
        StartCloud();ShowPage(initial);StartSync();
    }
    [DllImport("user32.dll",CharSet=CharSet.Unicode)]static extern IntPtr FindWindow(string cls,string title);
    [DllImport("user32.dll")]static extern bool SetForegroundWindow(IntPtr hwnd);
    [DllImport("user32.dll")]static extern bool ShowWindow(IntPtr hwnd,int action);
    [STAThread] static int Main(string[] args){
#if UI_TEST
        bool test=args.Contains("--check");
#else
        bool test=false;
#endif
        var prev=FindWindow(null,Caption);
        if(prev!=IntPtr.Zero&&!test){ShowWindow(prev,9);SetForegroundWindow(prev);return 0;}
        var app=new Application();
        app.DispatcherUnhandledException+=(s,e)=>{
            if(test){File.WriteAllText("check-error.txt",e.Exception.ToString());Environment.Exit(2);}
            MessageBox.Show(e.Exception.Message,Caption);e.Handled=true;
        };
        try{
            var w=new Center(args.Contains("--sync")?5:args.Contains("--english")?7:0);
            if(test)w.ContentRendered+=(s,e)=>w.Check();
            return app.Run(w);
        }catch(Exception ex){
            if(test)File.WriteAllText("check-error.txt",ex.ToString());
            else MessageBox.Show(ex.Message,Caption);
            return 1;
        }
    }
    void Check(){
        foreach(var theme in themes){
            var parts=theme.Split(' ');
            if(parts.Length!=keys.Length+1 || parts.Skip(1).Any(hex=>!Regex.IsMatch(hex,"^[0-9a-fA-F]{6}$")))
                throw new Exception("Invalid palette: "+parts[0]);
        }
        var legacy=new Dictionary<string,string>{{"menu_size","8"},{"accent","#abcdef"},{"background","bad"},{"english_case","6"}};
        RepairAppearance(legacy);
        if(legacy["menu_size"]!="8" || legacy["accent"]!="#abcdef" || legacy["background"]!="#1e1e20" ||
           legacy["english_case"]!="4" || legacy["code_font"]!="Consolas")throw new Exception("Legacy UI settings mismatch");
        CheckCloudCrypto();
        var probe=Path.Combine(Path.GetTempPath(),"fuxi-"+Guid.NewGuid().ToString("N")+".tsv");
        try{
            WriteStaged(probe,false,w=>ConvertTable(new[]{"---","...","你好\tni hao\t0"},true,w));
            if(File.ReadAllText(probe)!="nihao\t你好\tfull\t-4.6\n")throw new Exception("Rime conversion failed");
            try{
                WriteStaged(probe,false,w=>w.Write("duplicate"));
                throw new Exception("Duplicate import overwrote an existing table");
            }catch(IOException){}
            try{
                WriteStaged(probe,true,w=>ConvertTable(new[]{"a\t甲\tfull\t1","bad"},false,w));
                throw new Exception("Invalid row accepted");
            }catch(Exception ex)when(ex.Message=="请检查第 2 行"){}
            try{
                WriteStream(probe,true,stream=>{stream.WriteByte(42);throw new IOException("interrupted");});
                throw new Exception("Interrupted export reported success");
            }catch(IOException ex)when(ex.Message=="interrupted"){}
            var converted=ReadPeer(probe);
            if(!SameSnapshot(probe,converted) || SameSnapshot(probe,converted.Replace("好","吗")))
                throw new Exception("Snapshot comparison failed");
            if(!File.ReadAllText(probe).StartsWith("nihao") ||
                Directory.GetFiles(Path.GetTempPath(),Path.GetFileName(probe)+".*.tmp").Length!=0)
                throw new Exception("Failed import left partial data");
        }finally{File.Delete(probe);}
        Adjust("pinyin","ni","你","置顶");
        Adjust("english","invalid","local\fonly","提高");
        var exported=Exchange("");
        if(exported.Contains("local") || Count("priorities")!="2")throw new Exception("Control character handling failed");
        Adjust("english","invalid","local\fonly","忘记");
        if(!exported.Contains("你") || Exchange(exported)!=exported)throw new Exception("Sync replay failed");
        Adjust("pinyin","ni","你","忘记");
        Exchange(exported);
        if(Count("priorities")!="0")throw new Exception("Priority reset failed");
        for(int i=0;i<nav.Length;i++){
            if(nav[i]==null)continue;
            if(System.Windows.Automation.AutomationProperties.GetName(nav[i])!=pages[i])
                throw new Exception("Missing navigation accessibility name");
            ShowPage(i);UpdateLayout();
            var bmp=new RenderTargetBitmap((int)ActualWidth,(int)ActualHeight,96,96,PixelFormats.Pbgra32);
            bmp.Render(this);var enc=new PngBitmapEncoder();enc.Frames.Add(BitmapFrame.Create(bmp));
            using(var f=File.Create("check-"+i+".png"))enc.Save(f);
        }
        Close();
    }
}
