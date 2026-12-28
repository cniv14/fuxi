package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** The network never supplies code, a path, input actions, text to draw, or a WebView URL. */
internal enum class RemoteVisual(val id:String,val title:String,val path:String,val mime:String,val limit:Int) {
    COLOR("color","配色","/.well-known/fuxi-color.txt","text/plain",7),
    THEME("theme","渐变主题","/.well-known/fuxi-theme.json","application/json",1024),
    IMAGE("image","背景纹理","/.well-known/fuxi-texture.png","image/png",131072);

    fun validate(bytes:ByteArray):String {
        require(bytes.size in 1..limit)
        return when(this){
            COLOR->bytes.toString(Charsets.US_ASCII).also { require(it.matches(Regex("#[a-fA-F0-9]{6}"))) }
            THEME->theme(bytes)
            IMAGE->{
                checkPng(bytes)
                Base64.encodeToString(bytes,Base64.NO_WRAP)
            }
        }
    }
    private fun theme(bytes:ByteArray):String {
        val result=mutableMapOf<String,String>()
        JsonReader(bytes.decodeToString(throwOnInvalidSequence=true).reader()).use { reader ->
            reader.beginObject()
            while(reader.hasNext()){
                val name=reader.nextName()
                require(name !in result && name in listOf("start","end","axis","opacity"))
                if(name=="opacity"){
                    require(reader.peek()==JsonToken.NUMBER)
                    val n=reader.nextString().toInt()
                    require(n in 5..45)
                    result[name]=n.toString()
                }else {
                    require(reader.peek()==JsonToken.STRING)
                    val s=reader.nextString()
                    if(name=="axis")require(s in listOf("vertical","horizontal","diagonal"))
                    else require(s.matches(Regex("#[a-fA-F0-9]{6}")))
                    result[name]=s
                }
            }
            reader.endObject()
            require(reader.peek()==JsonToken.END_DOCUMENT && result.size==4)
        }
        // Store only the normalized four fields, never a remote JSON fragment.
        return listOf("start","end","axis","opacity").joinToString("|") { result.getValue(it) }
    }
    private fun checkPng(bytes:ByteArray){
        val input=ByteBuffer.wrap(bytes)
        require(input.long==0x89504e470d0a1a0aUL.toLong())
        var chunks=0
        var payload=0
        while(input.remaining()>=12){
            val size=input.int
            require(++chunks<=64 && size in 0..input.remaining()-8)
            val offset=input.position()
            val tag=input.int
            if(chunks==1){
                require(tag==0x49484452 && size==13)
                require(input.int in 1..512 && input.int in 1..512)
                require(input.get().toInt()==8 && input.get().toInt() in listOf(2,6))
                repeat(3){require(input.get().toInt()==0)}
            }else when(tag){
                0x49444154->payload+=size
                0x49454e44->require(size==0 && payload>0 && input.remaining()==4)
                else->error("纹理仅支持无附加块的静态 RGB/RGBA PNG")
            }
            input.position(offset+4+size)
            val crc=CRC32().apply { update(bytes,offset,4+size) }
            require(input.int==crc.value.toInt())
            if(tag==0x49454e44){
                val bitmap=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
                bitmap.recycle()
                return
            }
        }
        error("PNG 数据不完整")
    }
    fun drawable(c:Context,s:String):Drawable = when(this){
        COLOR->ColorDrawable((Color.parseColor(s) and 0xffffff) or 0x48000000)
        THEME->{
            val (a,b,axis,percent)=s.split('|')
            val direction=when(axis){
                "vertical"->GradientDrawable.Orientation.TOP_BOTTOM
                "horizontal"->GradientDrawable.Orientation.LEFT_RIGHT
                else->GradientDrawable.Orientation.TL_BR
            }
            GradientDrawable(direction,intArrayOf(Color.parseColor(a),Color.parseColor(b))).apply {
                alpha=percent.toInt().coerceIn(5,45)*255/100
            }
        }
        IMAGE->{
            val bytes=Base64.decode(s,Base64.NO_WRAP)
            val bitmap=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
            BitmapDrawable(c.resources,bitmap).apply { alpha=88 }
        }
    }
}
