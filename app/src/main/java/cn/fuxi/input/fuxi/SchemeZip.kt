package cn.fuxi.input.fuxi

import java.util.zip.CRC32
import java.util.zip.Inflater

/** Match server/sync.py valid_scheme, including streaming writers and reordered directories. */
internal object SchemeZip {
    // Opening a document with "wt" may immediately truncate it.
    fun save(data:ByteArray,open:()->java.io.OutputStream){
        validate(data)
        open().use { it.write(data) }
    }

    fun validate(data:ByteArray) {
        try { verify(data) }
        catch(e:Exception){ throw IllegalArgumentException("方案 ZIP 损坏、超限或格式不支持，已停止传输",e) }
    }

    private fun verify(data:ByteArray){
        require(data.size in 22..32*1024*1024)
        fun word(i:Int)=(data[i].toInt() and 255) or ((data[i+1].toInt() and 255) shl 8)
        fun int(i:Int)=word(i) or (word(i+2) shl 16)
        val end=(data.size-22 downTo maxOf(0,data.size-65557)).first { int(it)==0x06054b50 }
        val count=word(end+10)
        val dir=int(end+16)
        require(int(end+4)==0 && count in 1..1500 && word(end+8)==count &&
            dir in 0..end && int(end+12)==end-dir && end+22+word(end+20)==data.size)
        val names=HashSet<String>()
        val entries=HashMap<Int,Int>()
        var total=0
        var p=dir
        repeat(count){
            require(p+46<=end && int(p)==0x02014b50 && word(p+34)==0)
            val length=int(p+24)
            val n=word(p+28)
            val next=p+46+n+word(p+30)+word(p+32)
            require(length in 0..(192*1024*1024-total) && n in 1..1200 && next<=end)
            val name=data.decodeToString(p+46,p+46+n,throwOnInvalidSequence=true)
            require(name.codePointCount(0,name.length)<=300 && names.add(name) &&
                name.none { it=='\\' || it==':' || it=='\u0000' } &&
                name.removeSuffix("/").split('/').none { it.isEmpty() || it=="." || it==".." } &&
                (!name.endsWith('/') || length==0))
            require(entries.put(int(p+42),p)==null)
            total+=length
            p=next
        }
        require(p==end && total>0)
        val buffer=ByteArray(32768)
        var pos=0
        while(entries.isNotEmpty()){
            val c=requireNotNull(entries.remove(pos))
            val flags=word(c+8)
            val method=word(c+10)
            val packed=int(c+20)
            val length=int(c+24)
            val n=word(c+28)
            require(pos+30<=dir && int(pos)==0x04034b50 && flags and 0x80e.inv()==0 &&
                int(pos+6)==int(c+8) && word(pos+26)==n)
            val start=pos+30+n+word(pos+28)
            require(packed in 0..(dir-start) && (0 until n).all { data[pos+30+it]==data[c+46+it] })
            var info=pos+14
            pos=start+packed
            if(flags and 8!=0){
                if(int(pos)==0x08074b50)pos+=4
                info=pos
                pos+=12
            }
            require(pos<=dir && int(info)==int(c+16) && int(info+4)==packed && int(info+8)==length)
            val crc=CRC32()
            if(method==0){
                require(packed==length)
                crc.update(data,start,packed)
            }else{
                require(method==8)
                val inflater=Inflater(true)
                try {
                    inflater.setInput(data,start,packed)
                    while(!inflater.finished()){
                        val size=inflater.inflate(buffer)
                        require((size>0 || inflater.finished()) && inflater.bytesWritten<=length)
                        crc.update(buffer,0,size)
                    }
                    require(inflater.remaining==0 && inflater.bytesWritten==length.toLong())
                }finally{ inflater.end() }
            }
            require(crc.value.toInt()==int(c+16))
        }
        require(pos==dir)
    }
}
