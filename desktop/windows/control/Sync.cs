partial class Center {
    [DllImport("FuxiSync.dll",CallingConvention=CallingConvention.Cdecl)]
    static extern IntPtr MergeProfile(byte[] id,byte[] now,byte[] before,byte[] current,byte[] peer);
    [DllImport("FuxiSync.dll",CallingConvention=CallingConvention.Cdecl)]
    static extern void FreeProfile(IntPtr p);
    static readonly Encoding Strict = new UTF8Encoding(false,true);
    static byte[] Arg(string s){
        if(s.Contains("\0"))throw new InvalidDataException("同步文件含无效字符");
        return Strict.GetBytes(s+"\0");
    }
    void Transaction(Action<IntPtr> run){
        if(sqlite3_open16(DB,out var db)!=0){if(db!=IntPtr.Zero)sqlite3_close(db);throw new IOException("无法打开词库");}
        try {
            Execute(db,"BEGIN IMMEDIATE");
            Execute(db,"CREATE TABLE IF NOT EXISTS choices(scheme TEXT,code TEXT,text TEXT,count INTEGER NOT NULL,PRIMARY KEY(scheme,code,text))");
            Execute(db,"CREATE TABLE IF NOT EXISTS phrases(scheme TEXT,code TEXT,text TEXT,components TEXT,count INTEGER NOT NULL,PRIMARY KEY(scheme,code,text))");
            Execute(db,"CREATE TABLE IF NOT EXISTS priorities(scheme TEXT,code TEXT,text TEXT,level INTEGER,PRIMARY KEY(scheme,code,text))");
            Execute(db,"CREATE TABLE IF NOT EXISTS corrections(scheme TEXT NOT NULL,code TEXT PRIMARY KEY,text TEXT NOT NULL)");
            Execute(db,"CREATE TABLE IF NOT EXISTS fx_state(id INTEGER PRIMARY KEY,device TEXT,snapshot TEXT)");
            run(db);
            Execute(db,"COMMIT");
        }finally{sqlite3_close(db);} // uncommitted changes are rolled back
    }
    void Adjust(string scheme,string code,string word,string action){
        Transaction(db=>{
            var k=new[]{scheme,code,word};
            const string where=" WHERE scheme=?1 AND code=?2 AND text=?3";
            var old=int.Parse(Execute(db,"SELECT level FROM priorities"+where,k).FirstOrDefault()?[0]??"0");
            int level=action=="置顶"?100:action=="提高"?(old==100?100:Math.Min(9,old+1)):
                action=="降低"?(old==100?0:Math.Max(-9,old-1)):0;
            if(action=="忘记"){
                Execute(db,"DELETE FROM choices"+where,k);
                Execute(db,"DELETE FROM phrases"+where,k);
                Execute(db,"DELETE FROM corrections"+where,k);
            }
            if(level==100)Execute(db,"UPDATE priorities SET level=9 WHERE scheme=?1 AND code=?2 AND level=100",scheme,code);
            if(level==0)Execute(db,"DELETE FROM priorities"+where,k);
            else Execute(db,"INSERT OR REPLACE INTO priorities VALUES(?,?,?,?)",scheme,code,word,level.ToString());
        });
    }
    string Exchange(string peer){
        string snapshot=null;
        Transaction(db=>{
            var state=Execute(db,"SELECT device,snapshot FROM fx_state WHERE id=1").FirstOrDefault();
            string device=state?[0]??Guid.NewGuid().ToString("N"), before=state?[1]??"";
            var rows=Execute(db,@"SELECT scheme,code,text,sum(n),max(custom),sum(level) FROM (
                SELECT scheme,code,text,count n,0 custom,0 level FROM choices UNION ALL
                SELECT scheme,code,text,count,1,0 FROM phrases UNION ALL
                SELECT scheme,code,text,0,0,level FROM priorities)
                WHERE scheme IN ('pinyin','wubi86','english') AND length(code) BETWEEN 1 AND 64
                AND code NOT GLOB '*[^a-zA-Z0-9`]*' AND length(text)>0 AND length(cast(text AS blob))<=256
                AND instr(code,char(0))=0 AND instr(text,char(0))=0
                AND text NOT GLOB ('*['||char(1)||'-'||char(31)||char(127)||']*') GROUP BY scheme,code,text");
            string current=string.Concat(rows.Select(r=>string.Join("\t",r)+"\n"));
            var now=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture);
            var ptr=MergeProfile(Arg(device),Arg(now),Arg(before),Arg(current),Arg(peer));
            if(ptr==IntPtr.Zero)throw new InvalidDataException("同步文件格式或校验错误，未更改本机词库");
            string[] result;
            try{
                int n=0;while(Marshal.ReadByte(ptr,n)!=0)n++;
                var b=new byte[n];Marshal.Copy(ptr,b,0,n);
                result=Strict.GetString(b).Split('\f');
            }finally{FreeProfile(ptr);}
            snapshot=result[1];
            foreach(var line in result[0].Split(new[]{'\n'},StringSplitOptions.RemoveEmptyEntries)){
                var a=line.Split('\t');var k=a.Take(3).ToArray();
                const string where=" WHERE scheme=?1 AND code=?2 AND text=?3";
                if(a[3]=="0"){
                    Execute(db,"DELETE FROM choices"+where,k);
                    Execute(db,"DELETE FROM phrases"+where,k);
                    Execute(db,"DELETE FROM corrections"+where,k);
                } else if(a[4]=="1"){
                    int selected=int.Parse(Execute(db,"SELECT count FROM choices"+where,k).FirstOrDefault()?[0]??"0");
                    int total=int.Parse(a[3]);
                    if(selected>=total){Execute(db,"DELETE FROM choices"+where,k);selected=0;}
                    Execute(db,"INSERT OR IGNORE INTO phrases VALUES(?,?,?,?,1)",a[0],a[1],a[2],string.Join("\t",k)+"\n");
                    Execute(db,"UPDATE phrases SET count=?4"+where,a[0],a[1],a[2],(total-selected).ToString());
                } else {
                    Execute(db,"DELETE FROM phrases"+where,k);
                    Execute(db,"INSERT OR REPLACE INTO choices VALUES(?,?,?,?)",a[0],a[1],a[2],a[3]);
                }
                if(a[5]=="0")Execute(db,"DELETE FROM priorities"+where,k);
                else Execute(db,"INSERT OR REPLACE INTO priorities VALUES(?,?,?,?)",a[0],a[1],a[2],a[5]);
            }
            if(before!=snapshot)Execute(db,"INSERT OR REPLACE INTO fx_state VALUES(1,?,?)",device,snapshot);
        });
        return snapshot;
    }
    string LinkFile=>Path.Combine(Build,"sync-folder.txt");
    string Linked=>File.Exists(LinkFile)?File.ReadAllText(LinkFile):"";
    const int MaxSyncBytes=32*1024*1024;
    static byte[] ReadTransferFile(string path,int minimum){
        // Check and read through one handle, including on a synced network folder.
        using(var stream=File.OpenRead(path)){
            long size=stream.Length;
            if(size<minimum || size>MaxSyncBytes)throw new InvalidDataException("文件为空、过短或超过 32 MiB");
            var bytes=new byte[(int)size];
            for(int offset=0;offset<bytes.Length;){
                int n=stream.Read(bytes,offset,bytes.Length-offset);
                if(n==0)throw new EndOfStreamException("读取时文件已变化，请重试");
                offset+=n;
            }
            if(stream.ReadByte()!=-1)throw new IOException("读取时文件已变化，请重试");
            return bytes;
        }
    }
    static string ReadPeer(string path)=>Strict.GetString(ReadTransferFile(path,10));
    static bool SameSnapshot(string path,string payload){
        if(!File.Exists(path))return false;
        var expected=Strict.GetBytes(payload);
        using(var input=File.OpenRead(path)){
            if(input.Length!=expected.Length)return false;
            var block=new byte[32768];
            int offset=0,n;
            while((n=input.Read(block,0,block.Length))>0){
                if(n>expected.Length-offset)return false;
                for(int i=0;i<n;i++)if(block[i]!=expected[offset++])return false;
            }
            return offset==expected.Length;
        }
    }
    bool exchanging;
    async void Transfer(string path,string mode,bool automatic=false){
        if(string.IsNullOrEmpty(path))return;
        if(automatic ? (exchanging || signingIn) : CloudBusy())return;
        exchanging=true;
        try{
            await System.Threading.Tasks.Task.Run(()=>{
                var source=mode=="folder"?Path.Combine(path,"Fuxi-Android.fxs"):path;
                var target=mode=="folder"?Path.Combine(path,"Fuxi-Windows.fxs"):path;
                if(mode=="folder"&&!Directory.Exists(path))throw new IOException("同步目录不可用");
                var payload=Exchange(mode=="export" || mode=="folder"&&!File.Exists(source)?"":ReadPeer(source));
                if(mode!="import" && !SameSnapshot(target,payload))Write(target,payload);
            });
            status.Text="词库同步完成    ·    "+DateTime.Now.ToString("HH:mm:ss");
        }catch(Exception ex){status.Text="同步失败    ·    "+ex.Message;}
        finally{exchanging=false;}
    }
    void SyncPage(){
        CloudPanel();
        var p=Card(content,"共享文件夹");
        Add(p,Text("在两端选择同一个已同步的私有目录。配置中心打开期间每分钟合并一次，关闭后暂停。",14,Muted),10);
        Add(p,Text(Linked==""?"尚未连接":Linked,14,Jade,true),10);
        var row=Add(p,Stack(true),12);
        Add(row,Btn("选择目录",()=>{
            using(var pick=new System.Windows.Forms.FolderBrowserDialog()){
                if(pick.ShowDialog()!=System.Windows.Forms.DialogResult.OK)return;
                if(!Confirm("在此目录明文同步个人词库？请只选择自己的私有目录。"))return;
                // The folder dialog runs a nested dispatcher. A timer may have started a transfer.
                if(CloudBusy())return;
                Write(LinkFile,pick.SelectedPath);ShowPage(5);Transfer(Linked,"folder");
            }
        },true),0,8);
        if(Linked!=""){
            Add(row,Btn("立即同步",()=>Transfer(Linked,"folder")),0,8);
            Add(row,Btn("断开",()=>{if(CloudBusy())return; File.Delete(LinkFile);ShowPage(5);}));
        }
        var q=Card(content,"离线交换");
        Add(q,Text("支持拼音、五笔 86、英语的词频、自造词、候选优先级和忘记操作。重复导入同一文件不会重复计数。",14,Muted),9);
        Add(q,Text("文件包含可读的个人词条和编码。仅导入自己的文件，打字日志、剪贴板和训练样本不参与同步。",13,Muted),9);
        row=Add(q,Stack(true),12);
        Add(row,Btn("导出词库",()=>{
            var d=new Microsoft.Win32.SaveFileDialog{FileName="Fuxi-Windows.fxs",Filter="伏羲同步文件|*.fxs"};
            if(d.ShowDialog()==true)Transfer(d.FileName,"export");
        }),0,8);
        Add(row,Btn("合并词库",()=>{
            var d=new Microsoft.Win32.OpenFileDialog{Filter="伏羲同步文件|*.fxs"};
            if(d.ShowDialog()==true&&Confirm("合并此文件中的词频与优先级，包含已忘记的词条操作？"))Transfer(d.FileName,"import");
        }));
    }
    void StartSync(){
        var poll=new DispatcherTimer{Interval=TimeSpan.FromMinutes(1)};
        poll.Tick+=(s,e)=>Transfer(Linked,"folder",true);poll.Start();
        Closed+=(s,e)=>poll.Stop();
        Transfer(Linked,"folder",true);
    }
}
