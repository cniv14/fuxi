package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptSandbox
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/** An author document is a container, never navigated or inserted into a WebView. */
internal class StudioArt private constructor(private val code:String,private val palette:String){
    companion object {
        fun read(file:File):StudioArt {
            val html=file.readBytes().decodeToString(throwOnInvalidSequence=true)
            fun block(tag:String):String {
                val opener="<$tag>"
                val start=html.indexOf(opener)
                val end=html.indexOf("</$tag>")
                require(start>=0 && start==html.lastIndexOf(opener) && end>start+opener.length) { "创作模板需要一个 $tag 块" }
                return html.substring(start+opener.length,end).trim()
            }
            val css=block("style")
            require(css.startsWith(":root{") && css.endsWith("}")) { "只支持 :root 颜色变量" }
            val values=JSONObject()
            for(row in css.drop(6).dropLast(1).trim().removeSuffix(";").split(';')){
                val key=row.substringBefore(':').trim()
                val value=row.substringAfter(':').trim()
                require(key.matches(Regex("--[a-z][a-z0-9-]{0,23}")) && value.matches(Regex("#[0-9a-fA-F]{6}")))
                require(!values.has(key.drop(2)) && values.length()<24)
                values.put(key.drop(2),value)
            }
            val source=block("script")
            require(source.isNotBlank())
            return StudioArt(source,values.toString())
        }
    }

    /** Settings worker only. Never run a third-party program with an IME or DOM object. */
    @android.annotation.TargetApi(29)
    fun render(c:Context,geometry:String?,background:Boolean,options:JSONObject):String {
        val cells=JSONArray()
        if(geometry!=null){
            val slots=JSONArray(geometry)
            for(i in 0 until slots.length()){
                val row=slots.getJSONArray(i)
                cells.put(JSONArray(List(4){ row.getInt(it) }))
            }
        }
        val large=background || geometry!=null
        val w=if(large)960 else 192
        val h=if(large)400 else 96
        val program="(function(){'use strict';\n"+code+"\nreturn JSON.stringify(paint($w,$h,$palette,$cells,$options));})()"
        val output=try { evaluate(c.applicationContext,program) }
        catch(_:Exception){ error("设备缺少受限脚本沙箱，或模板运行失败、超时。未运行网页。") }
        return try { raster(output,w,h) }
        catch(_:Exception){ error("绘制指令无效或输出过大，已保留原生界面") }
    }

    @android.annotation.TargetApi(29)
    private fun evaluate(c:Context,program:String):String {
        check(android.os.Build.VERSION.SDK_INT>=29 && JavaScriptSandbox.isSupported())
        val connection=JavaScriptSandbox.createConnectedInstanceAsync(c)
        val sandbox=try { connection.get(5,TimeUnit.SECONDS) }
        catch(e:Exception){
            connection.addListener({ runCatching { connection.get().close() } },c.mainExecutor)
            throw e
        }
        try {
            check(sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION))
            check(sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE))
            check(sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT))
            val limits=IsolateStartupParameters().apply {
                setMaxHeapSizeBytes(16L*1024*1024)
                setMaxEvaluationReturnSizeBytes(32768)
            }
            val isolate=sandbox.createIsolate(limits)
            try { return isolate.evaluateJavaScriptAsync(program).get(2,TimeUnit.SECONDS) }
            finally { isolate.close() }
        } finally { sandbox.close() }
    }

    private fun raster(output:String,w:Int,h:Int):String {
        require(output.length<=32768)
        val image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(image)
            val brush=Paint(Paint.ANTI_ALIAS_FLAG)
            JsonReader(output.reader()).use { reader ->
                fun number(max:Int):Int {
                    require(reader.peek()==JsonToken.NUMBER)
                    return reader.nextString().toInt().also { require(it in 0..max) }
                }
                reader.beginArray()
                var count=0
                while(reader.hasNext()){
                    require(++count<=256)
                    reader.beginArray()
                    val x=number(w)
                    val y=number(h)
                    val width=number(w-x)
                    val height=number(h-y)
                    val radius=number(minOf(width,height)/2)
                    require(width>0 && height>0 && reader.peek()==JsonToken.STRING)
                    val hex=reader.nextString()
                    require(hex.matches(Regex("#[0-9a-fA-F]{6}")))
                    reader.endArray()
                    brush.color=Color.parseColor(hex)
                    canvas.drawRoundRect(x.toFloat(),y.toFloat(),(x+width).toFloat(),(y+height).toFloat(),
                        radius.toFloat(),radius.toFloat(),brush)
                }
                reader.endArray()
                require(count>0 && reader.peek()==JsonToken.END_DOCUMENT)
            }
            val bytes=ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.PNG,100,bytes))
            require(bytes.size()<=if(w==192)49152 else 393216)
            return Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP)
        } finally { image.recycle() }
    }
}
