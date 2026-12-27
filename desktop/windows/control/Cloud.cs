partial class Center {
    static string ClipKey(string raw,string user){
        raw=raw.Trim().Normalize(NormalizationForm.FormC);
        if(Regex.IsMatch(raw,@"\A[A-Za-z0-9+/]{43}=\z"))return raw;
        int count=raw.Count(c=>!char.IsLowSurrogate(c));
        if(count<8||count>128||raw.Any(char.IsControl))throw new InvalidDataException("自定义口令需 8–128 个字符");
        var hex=BitConverter.ToString(Strict.GetBytes(raw)).Replace("-","").ToLowerInvariant();
        using(var kdf=new System.Security.Cryptography.Rfc2898DeriveBytes(hex,Strict.GetBytes("Fuxi/clip/v1/"+user),600000,System.Security.Cryptography.HashAlgorithmName.SHA256))
            return Convert.ToBase64String(kdf.GetBytes(32));
    }
    static string ClipCheck(string key){
        using(var hash=System.Security.Cryptography.SHA256.Create())
            return BitConverter.ToString(hash.ComputeHash(Convert.FromBase64String(key)),0,4).Replace("-","");
    }
    [DllImport("FuxiSync.dll",CallingConvention=CallingConvention.Cdecl)]
    static extern int ClipGcm(int seal,byte[] key,byte[] nonce,byte[] input,int length,[Out] byte[] output,[In,Out] byte[] tag);
    static byte[] RandomBytes(int n){
        var b=new byte[n];
        using(var rng=System.Security.Cryptography.RandomNumberGenerator.Create())rng.GetBytes(b);
        return b;
    }
    static byte[] ClipCrypt(bool seal,byte[] key,byte[] data){
        if(key.Length!=32 || (!seal && data.Length<=28))throw new InvalidDataException("请配置剪贴板专用密钥");
        var nonce=seal?RandomBytes(12):data.Take(12).ToArray();
        var tag=seal?new byte[16]:data.Skip(data.Length-16).ToArray();
        var input=seal?data:data.Skip(12).Take(data.Length-28).ToArray();
        if(input.Length<1 || input.Length>65536)throw new InvalidDataException("剪贴板限 64 KiB 文本");
        var output=new byte[input.Length];
        if(ClipGcm(seal?1:0,key,nonce,input,input.Length,output,tag)!=1)
            throw new InvalidDataException("无法解密，未修改剪贴板。核对两端校验码，换口令后手动发送新文本替换旧密文。");
        return seal?nonce.Concat(output).Concat(tag).ToArray():output;
    }
    static string SyncRoot(string input){
        var clean=new string(input.Where(c=>"\u200b\u200c\u200d\u2060\ufeff".IndexOf(c)<0)
            .Select(c=>c=='。'?'.':c>='\uff01'&&c<='\uff5e'?(char)(c-0xfee0):c).ToArray()).Trim();
        if(!clean.Contains("://"))clean="https://"+clean;
        clean=Regex.Replace(clean,@"(?i)/v1(?:/account)?/?\z","");
        if(clean.Contains("*"))throw new InvalidDataException("请输入完整 IP 地址或域名，不能含星号");
        if(!Regex.IsMatch(clean,@"\A(?i:https)://(?:[a-zA-Z0-9.-]+|\[[0-9a-fA-F:.]+\])(?::[0-9]{1,5})?/?\z") ||
            !Uri.TryCreate(clean,UriKind.Absolute,out var u) || u.Port<1 || u.Port>65535)
            throw new InvalidDataException("请填写 HTTPS 根地址，端口范围 1–65535");
        var authority=clean.Substring(8).TrimEnd('/');
        var raw=authority.Split(':')[0];
        if(Regex.IsMatch(raw,@"^[0-9.]+$") && (u.HostNameType!=UriHostNameType.IPv4 || raw!=u.Host))
            throw new InvalidDataException("请填写完整的四段 IPv4 地址");
        return u.GetLeftPart(UriPartial.Authority);
    }
    static void CheckSyncRoot(){
        const string root="https://192.0.2.41:8788";
        if(SyncRoot("192.0.2.41:8788")!=root || SyncRoot(root+"/v1/account/")!=root ||
            SyncRoot("sync.example.org/v1")!="https://sync.example.org" || SyncRoot(root+"\u200b")!=root || SyncRoot(" ＨＴＴＰＳ：／／１９２。０。２。４１：８７８８／\ufeff")!=root)
            throw new Exception("IP and port normalization failed");
        foreach(var bad in new[]{"http://example.com","https://192.0.＊＊.41:8788",root+"/path",root+"0","https://host:0","https://user@host"}){
            try{SyncRoot(bad);throw new Exception("Invalid sync URL accepted");}
            catch(InvalidDataException){}
        }
    }
    static string[] LoginFields(string[] old,string host,string user,string password){
        host=SyncRoot(host);
        user=new string(user.Where(c=>"\u200b\u200c\u200d\u2060\ufeff".IndexOf(c)<0)
            .Select(c=>c>='\uff01'&&c<='\uff5e'?(char)(c-0xfee0):c).ToArray()).Trim();
        if(!Regex.IsMatch(user,@"\A[a-zA-Z0-9_.-]{1,64}\z"))
            throw new InvalidDataException("账号限 1–64 位英文字母、数字、点、短横线和下划线");
        if(old[3]!="" && password==old[3])throw new InvalidDataException("登录密码不能使用剪贴板密钥");
        var next=new[]{host,user,password,"","0","0"};
        if(user==old[1] && old[0]!=""){
            try{
                if(host==SyncRoot(old[0]))Array.Copy(old,3,next,3,Math.Min(3,old.Length-3));
            }catch(InvalidDataException){ /* A bad saved address must not block a new login. */ }
        }
        return next;
    }
    void CheckCloudCrypto(){
#if UI_TEST
        if(ClipCheck(ClipKey("  ClipKey unit test 你好🎨  ","test"))!="970F7416")throw new Exception("Cross-platform clipboard key");
        const string loginRoot="https://192.0.2.41:8788";
        var old=new[]{loginRoot,"user","old","key","1","1"};
        var login=LoginFields(old,"１９２。０。２。４１：８７８８\u200b"," ｕｓｅｒ "," 测试:Secret#22 ");
        if(!login.Skip(3).SequenceEqual(old.Skip(3)) ||
           !LoginFields(old,"other.example","user","new").Skip(3).SequenceEqual(new[]{"","0","0"}))
            throw new Exception("Account scope");
        var probe=CreateRequest(new[]{loginRoot},"account",true);
        if(probe.Headers["Authorization"]!=null || probe.Credentials!=null || probe.AllowAutoRedirect ||
           probe.RequestUri.AbsoluteUri!=loginRoot+"/v1/account" || !ProbeMatches(401,"0") ||
           ProbeMatches(401,null) || ProbeMatches(200,"0"))throw new Exception("Anonymous probe");
        if(Backoff(1)!=10 || Backoff(3)!=40 || Backoff(8)!=120)throw new Exception("Backoff");
        var testRequest=CreateRequest(login,"account");
        if(testRequest.RequestUri.AbsoluteUri!=loginRoot+"/v1/account" || testRequest.AllowAutoRedirect ||
           Strict.GetString(Convert.FromBase64String(testRequest.Headers["Authorization"].Substring(6)))!="user: 测试:Secret#22 ")
            throw new Exception("Login request");
        SaveAccount(old);
        SaveAccount(login);
        if(!LoadAccount().SequenceEqual(login))throw new Exception("DPAPI login persistence");
        File.Delete(CloudFile);
#endif
        if(Patch("h\ns\tc\tw\t2\n","1\nh\ns\tc\tw\t1\n","h\ns\tc\tw\t2\n")!="h\ns\tc\tw\t2\n" ||
           Patch("h\na\n","1\nh\nb\n","out\na\nb\nc\n")!="out\nc\n" ||
           Patch("h\na\n","0\nh\na\n","h\na\n")!="")throw new Exception("word delta");
        if(Patch("h\na\n","1\n","new\na\nb\n")!="new\nb\n" ||
           Patch("h\na\n","0\n","h\na\n")!="h\na\n")throw new Exception("Empty delta base");
        CheckSyncRoot();
        var k=RandomBytes(32);
        var c=ClipCrypt(true,k,Strict.GetBytes("伏羲"));
        if(Strict.GetString(ClipCrypt(false,k,c))!="伏羲")throw new Exception("GCM");
        var origin=MakeStamp(k,c);
        if(!ReadStamp(k,c,origin).StartsWith(Environment.MachineName+"  ") ||
           !ReadStamp(k,k,origin).StartsWith("其他设备"))throw new Exception("Clip origin");
        c[14]^=1;
        try { ClipCrypt(false,k,c); throw new Exception("GCM authentication"); }
        catch(InvalidDataException){}
        // NIST AES-256-GCM, zero key and nonce, 16 zero plaintext bytes.
        var packet=Enumerable.Range(0,12).Select(i=>(byte)0).Concat(
            Enumerable.Range(0,32).Select(i=>Convert.ToByte("cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919".Substring(2*i,2),16))).ToArray();
        if(ClipCrypt(false,new byte[32],packet).Any(x=>x!=0))throw new Exception("GCM vector");
    }

    string CloudFile=>Path.Combine(Build,"cloud.dpapi");
    string[] LoadAccount(){
        if(!File.Exists(CloudFile))return new[]{"","","",""};
        var fields=Strict.GetString(System.Security.Cryptography.ProtectedData.Unprotect(
            File.ReadAllBytes(CloudFile),null,System.Security.Cryptography.DataProtectionScope.CurrentUser)).Split('\n');
        if(fields.Length!=4 && fields.Length!=6)throw new InvalidDataException("本机登录信息损坏，请重新登录");
        return fields;
    }
    void SaveAccount(string[] account){
        Directory.CreateDirectory(Build);
        var encrypted=System.Security.Cryptography.ProtectedData.Protect(
            Strict.GetBytes(string.Join("\n",account)),null,System.Security.Cryptography.DataProtectionScope.CurrentUser);
        var temp=CloudFile+"."+Guid.NewGuid().ToString("N");
        try{
            File.WriteAllBytes(temp,encrypted);
            if(File.Exists(CloudFile))File.Replace(temp,CloudFile,null);
            else File.Move(temp,CloudFile);
        }finally{if(File.Exists(temp))File.Delete(temp);}
    }
    static bool HasSchemeHeader(byte[] zip)=>zip.Length>=4 && zip[0]==0x50 && zip[1]==0x4b && zip[2]==3 && zip[3]==4;
    static bool ProbeMatches(int code,string revision)=>code==401 && revision=="0";
    static System.Net.HttpWebRequest CreateRequest(string[] a,string slot,bool probe=false){
        var u=new Uri(SyncRoot(a[0]));
        if(!probe && (!Regex.IsMatch(a[1],@"^[a-zA-Z0-9_.-]{1,64}$")||string.IsNullOrWhiteSpace(a[2])||a[2].IndexOfAny(new[]{'\r','\n'})>=0))
            throw new InvalidDataException("请检查用户名和密码");
        var req=(System.Net.HttpWebRequest)System.Net.WebRequest.Create(new Uri(u,"/v1/"+slot));
        req.AllowAutoRedirect=false;
        req.CachePolicy=new System.Net.Cache.RequestCachePolicy(System.Net.Cache.RequestCacheLevel.NoCacheNoStore);
        req.Timeout=req.ReadWriteTimeout=slot=="account"?12000:45000;
        if(!probe)req.Headers["Authorization"]="Basic "+Convert.ToBase64String(Strict.GetBytes(a[1]+":"+a[2]));
        return req;
    }
    static byte[] Request(string[] a,string slot,out string revision,byte[] body=null,string expected=null,bool probe=false,string stamp=null,Action<string> metadata=null){
        revision="";
        var req=CreateRequest(a,slot,probe);
        var u=req.RequestUri;
        if(stamp!=null)req.Headers["X-Fuxi-Clip"]=stamp;
        if(expected!=null)req.Headers["X-Revision"]=expected;
        try {
            if(body!=null){
                req.Method="PUT";
                req.ContentLength=body.Length;
                using(var w=req.GetRequestStream())w.Write(body,0,body.Length);
            }
            using(var r=(System.Net.HttpWebResponse)req.GetResponse()){
                if((int)r.StatusCode!=200)throw new IOException("HTTP "+(int)r.StatusCode+"，请填写最终 HTTPS 地址，不支持跳转");
                if(probe)throw new IOException("未登录却返回成功，请检查 /v1/account 是否指向伏羲服务");
                metadata?.Invoke(r.Headers["X-Fuxi-Clip"]);
                revision=r.Headers["X-Revision"];
                if(slot=="account" && (revision!="0" || r.ContentLength>0))
                    throw new IOException("该地址未返回伏羲登录响应，请检查 /v1/account 反向代理");
                if((slot=="delta"||slot=="clip") && !Regex.IsMatch(revision??"","^[0-9]+$"))throw new IOException("无效的词库版本");
                using(var stream=r.GetResponseStream())using(var m=new MemoryStream()){
                    int limit=slot=="clip"?65564:slot=="delta"?MaxSyncBytes+2:MaxSyncBytes;
                    if(r.ContentLength>limit)throw new InvalidDataException("同步响应过大");
                    var b=new byte[16384];int n;
                    while((n=stream.Read(b,0,b.Length))>0){
                        if(m.Length+n>limit)throw new InvalidDataException("同步响应过大");
                        m.Write(b,0,n);
                    }
                    return m.ToArray();
                }
            }
        }catch(System.Net.WebException ex){
            using(var res=ex.Response as System.Net.HttpWebResponse){
                switch(ex.Status){
                    case System.Net.WebExceptionStatus.TrustFailure:
                    case System.Net.WebExceptionStatus.SecureChannelFailure:
                        throw new IOException("HTTPS 验证失败，请检查证书信任及 IP 或域名是否匹配");
                    case System.Net.WebExceptionStatus.NameResolutionFailure:
                        throw new IOException("域名解析失败，请检查服务器地址");
                    case System.Net.WebExceptionStatus.ConnectFailure:
                        throw new IOException("连接失败，请检查端口 "+u.Port+" 的 HTTPS 监听及防火墙");
                    case System.Net.WebExceptionStatus.Timeout:
                        throw new IOException("连接超时，请检查网络和端口 "+u.Port);
                    case System.Net.WebExceptionStatus.ProxyNameResolutionFailure:
                        throw new IOException("无法解析代理地址，请检查 Windows 代理设置");
                }
                if(res!=null && (int)res.StatusCode>=500)
                    throw new IOException("HTTP "+(int)res.StatusCode+"，请检查 Ubuntu 的 fuxi 服务和 Nginx 反向代理");
                if(probe && res!=null && (int)res.StatusCode==401){
                    if(!ProbeMatches((int)res.StatusCode,res.Headers["X-Revision"]))
                        throw new IOException("已连接，但未收到伏羲版本头，请检查代理鉴权和 X-Revision");
                    return Array.Empty<byte>();
                }
                if(res!=null&&(int)res.StatusCode==429)throw new IOException("请求过于频繁，请稍后重试");
                if(res!=null&&(int)res.StatusCode==403)throw new IOException("服务器拒绝访问，请检查反向代理权限");
                if(res!=null&&(int)res.StatusCode==401)throw new LoginRejected();
                if(slot=="delta" && res!=null&&(int)res.StatusCode==404)throw new IOException("请先升级 Ubuntu 端 sync.py");
                if(res!=null&&(int)res.StatusCode==404)throw new IOException("未找到同步接口，请检查 /v1/ 反向代理");
                if(res!=null&&(int)res.StatusCode==409)throw new RevisionConflict();
                throw;
            }
        }
    }
    sealed class LoginRejected:IOException {
        public LoginRejected():base("账号或密码错误，请重新登录"){}
    }
    sealed class RevisionConflict:IOException {
        public RevisionConflict():base("其他设备刚更新，请稍后重试"){}
    }
    static string SnapshotHeader(string snapshot){
        int end=snapshot.IndexOf('\n');
        return end<0?snapshot:snapshot.Substring(0,end);
    }
    static IEnumerable<string> SnapshotRows(string snapshot,int headers=1){
        using(var reader=new StringReader(snapshot)){
            for(int i=0;i<headers;i++)reader.ReadLine();
            string row;
            while((row=reader.ReadLine())!=null)if(row.Length>0)yield return row;
        }
    }
    static string Patch(string before,string reply,string merged){
        if(!reply.StartsWith("1\n")&&!reply.StartsWith("0\n"))throw new IOException("请升级 Ubuntu 同步服务");
        if(reply=="1\n" && merged==before)return "";
        var known=new HashSet<string>(SnapshotRows(reply,2),StringComparer.Ordinal);
        if(reply[0]=='1'){
            string Key(string line){
                int end=-1;
                for(int i=0;i<3;i++){
                    end=line.IndexOf('\t',end+1);
                    if(end<0)return line;
                }
                return line.Substring(0,end);
            }
            if(known.Count==0)known.UnionWith(SnapshotRows(before));
            else{
                var replaced=new HashSet<string>(known.Select(Key),StringComparer.Ordinal);
                known.UnionWith(SnapshotRows(before).Where(line=>!replaced.Contains(Key(line))));
            }
        }
        var changed=new StringBuilder();
        foreach(var row in SnapshotRows(merged)){
            if(known.Contains(row))continue;
            if(changed.Length==0)changed.Append(SnapshotHeader(merged)).Append('\n');
            changed.Append(row).Append('\n');
        }
        return changed.ToString();
    }
    string SyncWords(string[] a){
        for(int attempt=0;;attempt++){
            string before="";
            Transaction(db=>{before=Execute(db,"SELECT snapshot FROM fx_state WHERE id=1").FirstOrDefault()?[0]??"";});
            var reply=Strict.GetString(Request(a,"delta",out var rev,null,before.Length==0?"0":SnapshotHeader(before)));
            if(!reply.StartsWith("0\n")&&!reply.StartsWith("1\n"))throw new IOException("无效的增量响应");
            string merged=Exchange(reply.Substring(2));
            var patch=Patch(before,reply,merged);
            if(patch=="")return reply=="1\n"?"词库已是最新":"词库已合并，无需上传";
            try{
                Request(a,"delta",out _,Strict.GetBytes(patch),rev);
                return "词库已合并，上传 "+(patch.Count(c=>c=='\n')-1)+" 条变动";
            }
            catch(RevisionConflict)when(attempt<2){System.Threading.Thread.Sleep(500*(attempt+1));}
        }
    }
    [DllImport("user32.dll")] static extern uint GetClipboardSequenceNumber();
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    uint seenClip;
    IntPtr seenWindow;
    DateTime nextSync, nextPoll;
    string clipRev="0",lastText="",pendingClip;
    bool autoWords,autoClip;
    int failures;
    bool loginRejected;
    TextBlock syncSummary;
    string syncMessage="";
    bool syncError;
    static int Backoff(int count)=>Math.Min(120,10 << Math.Min(4,Math.Max(0,count-1)));
    void ReportSync(string message,bool error=false){
        syncMessage=DateTime.Now.ToString("HH:mm:ss")+"    "+message;
        syncError=error;
        if(current==5 && syncSummary!=null){
            syncSummary.Text=syncMessage;
            syncSummary.Foreground=Paint(error?"#B44232":Jade);
        }
    }
    void SetAuto(string[] a){
        failures=0;syncMessage="";syncError=false;
        autoWords=a.Length>4 && a[4]=="1";
        autoClip=a.Length>5 && a[5]=="1" && a[3]!="";
        seenClip=GetClipboardSequenceNumber();
        pendingClip=null;clipRev="0";lastText="";lastOrigin="";
        nextSync=DateTime.MinValue;nextPoll=DateTime.MinValue;
    }
    static string PacketId(byte[] packet){
        using(var sha=System.Security.Cryptography.SHA256.Create())return Convert.ToBase64String(sha.ComputeHash(packet));
    }
    static string MakeStamp(byte[] key,byte[] packet){
        string value="FX1\n"+PacketId(packet)+"\n"+DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()+"\n"+Environment.MachineName;
        return Convert.ToBase64String(ClipCrypt(true,key,Strict.GetBytes(value)));
    }
    static string ReadStamp(byte[] key,byte[] packet,string stamp){
        if(!string.IsNullOrEmpty(stamp)&&stamp.Length<=1024)try{
            var f=Strict.GetString(ClipCrypt(false,key,Convert.FromBase64String(stamp))).Split('\n');
            if(f.Length==4&&f[0]=="FX1"&&f[1]==PacketId(packet)&&long.TryParse(f[2],out var ms)
                && f[3].Length<=100&&!f[3].Any(char.IsControl))
                return f[3]+"  "+DateTimeOffset.FromUnixTimeMilliseconds(ms).ToLocalTime().ToString("MM-dd HH:mm");
        }catch(Exception){ /* Metadata from an incompatible client is optional. */ }
        return "其他设备  "+DateTime.Now.ToString("MM-dd HH:mm")+" 收到";
    }
    string lastOrigin="";
    string TransferClip(string[] a,string text,bool force=false){
        var key=Convert.FromBase64String(a[3]);
        string stamp=null;
        var data=Request(a,"clip",out var rev,null,force?"0":clipRev,metadata:x=>stamp=x);
        string remote="";
        try{if(data.Length!=0)remote=Strict.GetString(ClipCrypt(false,key,data));}
        catch(InvalidDataException)when(force && text!=null){ /* confirmed manual replacement after key rotation */ }
        if(text!=null){
            if(text.Contains(a[3]) || text==a[2])throw new IOException("不能发送剪贴板密钥或登录密码");
            if((data.Length!=0?remote:lastText)!=text)
            {
                var packet=ClipCrypt(true,key,Strict.GetBytes(text));
                Request(a,"clip",out rev,packet,rev,stamp:MakeStamp(key,packet));
            }
            lastText=text;lastOrigin=Environment.MachineName+"  "+DateTime.Now.ToString("MM-dd HH:mm");
        }else if(data.Length>0){lastText=remote;lastOrigin=ReadStamp(key,data,stamp);}
        clipRev=rev;
        return text==null?remote:"";
    }
    void ReceiveClip(string text){
        if(string.IsNullOrEmpty(text))return;
        // TransferClip has already advanced the revision. A busy clipboard must
        // not turn the next retry into an "unchanged" response.
        try{Clipboard.SetText(text);}
        catch(ExternalException){clipRev="0";throw;}
        ReportSync("已接收 · "+lastOrigin);
        seenClip=GetClipboardSequenceNumber();
    }
    static bool ProtectedClipboard()=>
        Clipboard.ContainsData("ExcludeClipboardContentFromMonitorProcessing") ||
        Clipboard.ContainsData("CanIncludeInClipboardHistory") ||
        Clipboard.ContainsData("CanUploadToCloudClipboard");
    bool signingIn;
    async void SyncTick(){
        if(signingIn||loginRejected)return;
        if(!autoWords&&!autoClip)return;
        var seq=GetClipboardSequenceNumber();
        if(seq!=seenClip)nextPoll=DateTime.MinValue;
        if(!autoClip)seenClip=seq;
        if(autoClip&&seq!=seenClip){
            try{
                pendingClip=null;
                if(!ProtectedClipboard() && Clipboard.ContainsText()){
                    var t=Clipboard.GetText();
                    if(seq!=GetClipboardSequenceNumber())return;
                    if(!string.IsNullOrWhiteSpace(t)&&Strict.GetByteCount(t)<=65536)pendingClip=t;
                }
                seenClip=seq;
            }catch(ExternalException){return;}
        }
        var window=GetForegroundWindow();
        var now=DateTime.UtcNow;
        if(exchanging||now<nextSync||pendingClip==null&&window==seenWindow&&now<nextPoll)return;
        seenWindow=window;
        nextPoll=now.AddSeconds(10);
        nextSync=now.AddSeconds(2);
        exchanging=true;
        try{
            var account=LoadAccount();
            var text=pendingClip;
            string summary="";
            Exception clipError=null;
            if(autoClip)try{
                if(ProtectedClipboard() || seq!=GetClipboardSequenceNumber()){
                    summary="剪贴板已受保护或正在变化，跳过本次同步";
                }else{
                    var received=await System.Threading.Tasks.Task.Run(()=>TransferClip(account,text));
                    if(seq==GetClipboardSequenceNumber()){
                        pendingClip=null;
                        if(text==null)ReceiveClip(received);
                        summary=text!=null?"剪贴板已同步":received.Length>0?"来自 "+lastOrigin:lastOrigin!=""?"剪贴板 · "+lastOrigin:"剪贴板已是最新";
                    }
                }
            }catch(LoginRejected){throw;}
            catch(Exception failure){clipError=failure;}
            if(autoWords){
                var words=await System.Threading.Tasks.Task.Run(()=>SyncWords(account));
                summary=words+(summary==""?"":"    ·    "+summary);
            }
            if(clipError!=null)throw clipError;
            failures=0;
            ReportSync(summary);
        }catch(LoginRejected e){
            loginRejected=true;
            pendingClip=null;
            ReportSync("自动同步暂停    ·    "+e.Message,true);
        }catch(Exception e){
            int wait=Backoff(++failures);
            nextSync=DateTime.UtcNow.AddSeconds(wait);
            ReportSync(e.Message+"    ·    "+wait+" 秒后重试",true);
        }finally{exchanging=false;}
    }
    IntPtr SyncFocus(IntPtr hwnd,int msg,IntPtr w,IntPtr l,ref bool handled){
        if(msg==0x8345)nextPoll=DateTime.MinValue;
        return IntPtr.Zero;
    }
    void StartCloud(){
        // Raw csc builds can inherit the pre-4.7 .NET Framework TLS defaults.
        AppContext.SetSwitch("Switch.System.Net.DontEnableSystemDefaultTlsVersions",false);
        AppContext.SetSwitch("Switch.System.Net.DontEnableSchUseStrongCrypto",false);
        System.Net.ServicePointManager.SecurityProtocol=System.Net.SecurityProtocolType.SystemDefault;
        SourceInitialized+=(s,e)=>((System.Windows.Interop.HwndSource)PresentationSource.FromVisual(this)).AddHook(SyncFocus);
        try{SetAuto(LoadAccount());}catch{autoWords=autoClip=false;}
        var timer=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(650)};
        timer.Tick+=(s,e)=>SyncTick();
        timer.Start();
        Closed+=(s,e)=>timer.Stop();
    }
    bool CloudBusy(){
        if(!exchanging && !signingIn)return false;
        status.Text="连接正忙，请在当前操作完成后重试";
        return true;
    }
    async void CloudRun(Func<string> task,Action<string> done=null){
        if(CloudBusy())return;
        exchanging=true;
        status.Text="正在连接…";
        try{
            var result=await System.Threading.Tasks.Task.Run(task);
            done?.Invoke(result);
            status.Text=(done==null && result!=""?result:"已完成")+"    ·    "+DateTime.Now.ToString("HH:mm:ss");
        }catch(Exception e){status.Text="未完成    ·    "+e.Message;}
        finally{exchanging=false;}
    }
    void CloudPanel(){
        var box=Card(content,"私有云    ·    HTTPS");
        string[] account;
        try{account=LoadAccount();}catch{account=new[]{"","","",""};}
        if(account[0]!=""){
            Add(box,Text(account[1]+"    ·    "+account[0],15,Ink,true),10);
            syncSummary=Add(box,Text(loginRejected?"自动同步暂停，请重新登录":syncMessage!=""?syncMessage:
                autoWords||autoClip?"等待首次自动同步":"自动同步已关闭",13,syncError||loginRejected?"#B44232":Jade),6);
        }
        var panel=box;
        if(account[0]!=""){
            panel=Stack();
            Add(box,new Expander{Header="连接检测与重新登录",Content=panel,IsExpanded=loginRejected},12);
        }
        Add(panel,Text("服务器地址    ·    默认 HTTPS，支持域名或 IP:端口，例如 192.0.2.41:8788",13,Muted),10);
        var host=Add(panel,new TextBox{Text=account[0],Padding=new Thickness(6)},4);
        System.Windows.Automation.AutomationProperties.SetName(host,"服务器地址");
        Add(panel,Text("账号",13,Muted),10);
        var user=Add(panel,new TextBox{Text=account[1],Padding=new Thickness(6)},4);
        System.Windows.Automation.AutomationProperties.SetName(user,"账号");
        InputMethod.SetIsInputMethodEnabled(host,false);
        InputMethod.SetIsInputMethodEnabled(user,false);
        Add(panel,Text("登录密码    ·    与剪贴板密钥分开",13,Muted),10);
        var pass=Add(panel,new PasswordBox{Padding=new Thickness(6)},4);
        System.Windows.Automation.AutomationProperties.SetName(pass,"登录密码");
        var feedback=Add(panel,Text(account[0]==""?"":"已保存登录信息。仅更换账号或密码时需要重新登录。",13,Muted),8);
        var row=Add(panel,Stack(true),10);
        async void Login(){
            if(signingIn)return;
            signingIn=true;
            try{
                var a=LoginFields(account,host.Text,user.Text,pass.Password);
                if(string.IsNullOrWhiteSpace(a[2]))throw new InvalidDataException("请输入登录密码");
                host.Text=a[0];user.Text=a[1];
                host.IsEnabled=user.IsEnabled=pass.IsEnabled=false;
                feedback.Text="等待当前同步完成…";
                while(exchanging){
                    await System.Threading.Tasks.Task.Delay(150);
                    if(!box.IsLoaded)return;
                }
                exchanging=true;
                try{
                    feedback.Text="正在登录…";
                    await System.Threading.Tasks.Task.Run(()=>{Request(a,"account",out _);SaveAccount(a);});
                    pass.Clear();
                    loginRejected=false;
                    SetAuto(a);
                    if(current==5)ShowPage(5);
                    status.Text="登录成功    ·    "+a[1];
                }finally{exchanging=false;}
            }catch(Exception e){
                feedback.Foreground=Paint("#B44232");
                feedback.Text=status.Text="登录失败    ·    "+e.Message;
            }finally{
                host.IsEnabled=user.IsEnabled=pass.IsEnabled=true;
                signingIn=false;
            }
        }
        pass.KeyDown+=(s,e)=>{if(e.Key==Key.Enter){e.Handled=true;Login();}};
        Add(row,Btn(account[0]==""?"登录":"重新登录",Login,true),0,8);
        Add(row,Btn("检测连接",async ()=>{
            if(signingIn)return;
            signingIn=true;
            host.IsEnabled=false;
            feedback.Text="正在检测 HTTPS 和伏羲接口，不发送账号或密码…";
            feedback.Foreground=Paint(Muted);
            try{
                string root=SyncRoot(host.Text);
                host.Text=root;
                var watch=Stopwatch.StartNew();
                await System.Threading.Tasks.Task.Run(()=>Request(new[]{root},"account",out _,probe:true));
                feedback.Foreground=Paint(Jade);
                feedback.Text="HTTPS 和登录接口正常    ·    "+watch.ElapsedMilliseconds+" ms    ·    尚未验证账号";
            }catch(Exception e){
                feedback.Foreground=Paint("#B44232");
                feedback.Text="检测失败    ·    "+e.Message;
            }finally{host.IsEnabled=true;signingIn=false;}
        }),0,8);
        if(account[0]=="")return;
        Add(row,Btn("退出并清除本机密钥",()=>{
            if(!CloudBusy() && Confirm("确认已备份密钥？")){
                File.Delete(CloudFile);loginRejected=false;SetAuto(LoadAccount());ShowPage(5);
            }
        }));
        Add(box,Text("词库和方案在服务器可读。剪贴板使用独立密钥端到端加密。",13,Muted),12);
        row=Add(box,Stack(true),10);
        Add(box,Text("配置中心运行时自动同步，可最小化。关闭后暂停。复制和剪切会发送加密文本，接收会更新系统剪贴板。",13,Muted),8);
        var switches=Add(box,Stack(true),8);
        Action<bool,bool> configure=(words,clip)=>{
            if(CloudBusy())return;
            var updated=account.Take(4).Concat(new[]{words?"1":"0",clip?"1":"0"}).ToArray();
            SaveAccount(updated);SetAuto(updated);ShowPage(5);
        };
        Add(switches,Btn(autoWords?"关闭词库自动同步":"开启词库自动同步",()=>configure(!autoWords,autoClip),autoWords),0,8);
        if(account[3]!="")Add(switches,Btn(autoClip?"关闭剪贴板自动同步":"开启剪贴板自动同步",()=>{
            if(autoClip||Confirm("配置中心运行时自动加密发送新复制或剪切的文本，接收时替换系统剪贴板？"))configure(autoWords,!autoClip);
        },autoClip));
        Add(row,Btn("合并词库",()=>CloudRun(()=>SyncWords(account)),true),0,8);
        Add(row,Btn("上传方案",()=>{
            var d=new Microsoft.Win32.OpenFileDialog{Filter="Rime ZIP|*.zip"};
            if(d.ShowDialog()!=true||!Confirm("替换云端方案 ZIP？"))return;
            CloudRun(()=>{
                var zip=ReadTransferFile(d.FileName,4);
                if(!HasSchemeHeader(zip))throw new InvalidDataException("请选择方案 ZIP");
                Request(account,"scheme",out _,zip);return "";
            });
        }),0,8);
        Add(row,Btn("下载方案",()=>{
            var d=new Microsoft.Win32.SaveFileDialog{FileName="Fuxi-Rime.zip",Filter="Rime ZIP|*.zip"};
            if(d.ShowDialog()==true)CloudRun(()=>{
                var zip=Request(account,"scheme",out _);
                if(zip.Length==0)throw new IOException("云端暂无方案");
                if(!HasSchemeHeader(zip))throw new InvalidDataException("云端方案缺少 ZIP 文件头");
                WriteStream(d.FileName,true,stream=>stream.Write(zip,0,zip.Length));return "";
            });
        }));
        Add(box,Text("剪贴板    ·    同一账号的两端填相同口令，至少 8 个字符，建议用多个不相关的词。也支持旧版随机密钥。",13,Muted),14);
        if(account[3]!="")Add(box,Text("校验码  "+ClipCheck(account[3])+"    ·    两端一致后分别开启同步。换密钥后先手动发送新文本。",13,Jade),8);
        var key=Add(box,new PasswordBox{Padding=new Thickness(6)},8);
        System.Windows.Automation.AutomationProperties.SetName(key,"剪贴板同步口令");
        row=Add(box,Stack(true),8);
        Add(row,Btn("保存密钥",()=>{
            if(CloudBusy())return;
            var value=key.Password.Trim();
            if(value==account[2].Trim())throw new InvalidDataException("请使用不同于登录密码的口令");
            if(account[3]!=""&&!Confirm("替换本机密钥？旧密文仍需要原密钥。"))return;
            CloudRun(()=>ClipKey(value,account[1]),derived=>{
                if(derived==account[3])return;
                var updated=new[]{account[0],account[1],account[2],derived,autoWords?"1":"0","0"};
                SaveAccount(updated);SetAuto(updated);key.Clear();
                if(current==5)ShowPage(5);
            });
            status.Text="正在生成本机密钥…";
        }),0,8);
        Add(row,Btn("生成密钥",()=>{
            var value=Convert.ToBase64String(RandomBytes(32));
            MessageBox.Show("请离线备份并填入另一端，再点保存密钥。\n"+value,Caption);
            key.Password=value;
        }),0,8);
        if(account[3]=="")return;
        Add(row,Btn("发送文本",()=>{
            if(!Confirm("加密发送当前文本并替换云端剪贴板？旧密文会被覆盖。"))return;
            var text=Clipboard.GetText();
            CloudRun(()=>TransferClip(account,text,true));
        }),0,8);
        Add(row,Btn("接收文本",()=>CloudRun(()=>TransferClip(account,null,true),ReceiveClip)));
    }
}
