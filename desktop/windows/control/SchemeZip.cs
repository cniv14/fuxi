// Keep the transfer limits in sync with server/sync.py valid_scheme.
internal sealed class SchemeZip {
    readonly byte[] data;
    SchemeZip(byte[] bytes){data=bytes;}
    static void Require(bool ok){
        if(!ok)throw new InvalidDataException("方案 ZIP 损坏、超限或格式不支持，已停止传输");
    }
    int Word(int i){return data[i]|(data[i+1]<<8);}
    int Int(int i){return Word(i)|(Word(i+2)<<16);}
    public static void Validate(byte[] bytes){
        try{new SchemeZip(bytes).Verify();}
        catch(IOException e){throw new InvalidDataException("方案 ZIP 解压失败",e);}
        catch(DecoderFallbackException e){throw new InvalidDataException("方案 ZIP 文件名不是 UTF-8",e);}
    }

    void Verify(){
        Require(data.Length>=22 && data.Length<=32*1024*1024);
        int end=data.Length-22;
        while(end>=Math.Max(0,data.Length-65557) && Int(end)!=0x06054b50)end--;
        Require(end>=Math.Max(0,data.Length-65557));
        int count=Word(end+10), dir=Int(end+16);
        Require(Int(end+4)==0 && count>=1 && count<=1500 && Word(end+8)==count &&
            dir>=0 && dir<=end && Int(end+12)==end-dir && end+22+Word(end+20)==data.Length);
        var names=new HashSet<string>();
        var entries=new Dictionary<int,int>();
        var utf8=new UTF8Encoding(false,true);
        int p=dir,total=0;
        for(int i=0;i<count;i++){
            Require(p+46<=end && Int(p)==0x02014b50 && Word(p+34)==0);
            int length=Int(p+24), n=Word(p+28), local=Int(p+42);
            int next=p+46+n+Word(p+30)+Word(p+32);
            Require(length>=0 && length<=192*1024*1024-total && n>=1 && n<=1200 && next<=end);
            string name=utf8.GetString(data,p+46,n);
            bool folder=name.EndsWith("/",StringComparison.Ordinal);
            Require(name.Count(ch=>!char.IsLowSurrogate(ch))<=300 && names.Add(name) &&
                name.IndexOfAny(new[]{'\\',':','\0'})<0 && (!folder || length==0) &&
                (folder?name.Substring(0,name.Length-1):name).Split('/').All(s=>s!="" && s!="." && s!=".."));
            Require(!entries.ContainsKey(local));
            entries.Add(local,p);
            total+=length;
            p=next;
        }
        Require(p==end && total>0);
        var buffer=new byte[32768];
        int pos=0;
        while(entries.Count>0){
            int c;
            Require(entries.TryGetValue(pos,out c));
            entries.Remove(pos);
            int flags=Word(c+8), method=Word(c+10), packed=Int(c+20), length=Int(c+24), n=Word(c+28);
            Require(pos+30<=dir && Int(pos)==0x04034b50 && (flags & ~0x80e)==0 &&
                Int(pos+6)==Int(c+8) && Word(pos+26)==n && (method==8 || method==0 && packed==length));
            int start=pos+30+n+Word(pos+28);
            Require(packed>=0 && packed<=dir-start);
            for(int j=0;j<n;j++)Require(data[pos+30+j]==data[c+46+j]);
            int info=pos+14;
            pos=start+packed;
            if((flags&8)!=0){
                if(Int(pos)==0x08074b50)pos+=4;
                info=pos;
                pos+=12;
            }
            Require(pos<=dir && Int(info)==Int(c+16) && Int(info+4)==packed && Int(info+8)==length);
            using(var bytes=method==0?new MemoryStream(data,start,packed):new DeflatePayload(data,start,packed))
            using(Stream input=method==0?(Stream)bytes:new System.IO.Compression.DeflateStream(
                bytes,System.IO.Compression.CompressionMode.Decompress,true)){
                uint crc=uint.MaxValue;
                int actual=0,read;
                while((read=input.Read(buffer,0,buffer.Length))>0){
                    actual+=read;
                    Require(actual<=length);
                    for(int j=0;j<read;j++)crc=Table[(crc^buffer[j])&255]^(crc>>8);
                }
                Require(actual==length && ~crc==unchecked((uint)Int(c+16)) && bytes.Position==bytes.Length);
            }
        }
        Require(pos==dir);
    }
    // DeflateStream may read ahead past the end marker, and some frameworks
    // silently return partial output on EOF. Reserve the last byte as a probe.
    sealed class DeflatePayload : MemoryStream {
        internal DeflatePayload(byte[] source,int start,int size):base(source,start,size){}
        public override int Read(byte[] buffer,int offset,int count){
            if(count==0)return 0;
            long remaining=Length-Position;
            Require(remaining>0);
            return base.Read(buffer,offset,remaining==1?1:Math.Min(count,(int)remaining-1));
        }
    }
    static readonly uint[] Table=BuildTable();
    static uint[] BuildTable(){
        var table=new uint[256];
        for(uint i=0;i<256;i++){
            uint x=i;
            for(int j=0;j<8;j++)x=(x>>1)^((x&1)==0?0u:0xedb88320u);
            table[i]=x;
        }
        return table;
    }
}

partial class Center {
    static void SaveScheme(string path,byte[] zip){
        SchemeZip.Validate(zip);
        WriteStream(path,true,stream=>stream.Write(zip,0,zip.Length));
    }
}
