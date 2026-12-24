package cn.fuxi.input.fuxi

import android.app.Service
import android.content.Intent
import android.graphics.*
import android.os.*
import java.io.*
import java.util.zip.ZipInputStream
import org.json.JSONObject
import kotlin.math.*

internal class PetPack(input:InputStream) {
    private val files=HashMap<String,ByteArray>()
    private val base:String
    val refs:JSONObject
    val groups:List<String>
    init {
        var total=0
        var count=0
        ZipInputStream(input.buffered()).use { z ->
            val buf=ByteArray(32768)
            while(true) {
                val entry=z.nextEntry ?: break
                val name=entry.name.replace('\\','/')
                require(++count<=1024 && name.length<=512 && ".." !in name.split('/'))
                val use=listOf(".json",".moc3",".png").any { name.endsWith(it,true) } && !name.startsWith("__MACOSX/")
                val out=ByteArrayOutputStream()
                while(true){
                    val n=z.read(buf)
                    if(n<0) break
                    total+=n
                    require(total<=96*1024*1024 && out.size()+n<=32*1024*1024) { "模型解压后过大" }
                    if(use) out.write(buf,0,n)
                }
                if(use) require(files.put(name,out.toByteArray())==null)
            }
        }
        val name=files.keys.singleOrNull { it.endsWith(".model3.json",true) } ?: error("ZIP 里需要一个 .model3.json")
        base=name.substringBeforeLast('/',"").let { if(it.isEmpty()) "" else "$it/" }
        refs=JSONObject(files.getValue(name).decodeToString()).getJSONObject("FileReferences")
        require(moc().size in 128..16777216 && moc().take(4).toByteArray().decodeToString()=="MOC3") { "模型缺少有效的 MOC3" }
        val atlas=refs.getJSONArray("Textures")
        require(atlas.length() in 1..12)
        for(i in 0 until atlas.length()) file(atlas.getString(i))
        groups=refs.optJSONObject("Motions")?.keys()?.asSequence()?.filter { it.length in 1..64 && it.none(Char::isISOControl) }?.sorted()?.take(60)?.toList().orEmpty()
    }
    private fun file(path:String)=files[base+path.replace('\\','/').removePrefix("./")] ?: error("模型缺少资源")
    fun moc()=file(refs.getString("Moc"))
    fun textures():Array<Bitmap>{
        val list=refs.getJSONArray("Textures")
        return Array(list.length()){ i ->
            val data=file(list.getString(i))
            val o=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(data,0,data.size,o)
            require(o.outWidth in 1..8192 && o.outHeight in 1..8192)
            while(max(o.outWidth,o.outHeight)/o.inSampleSize.coerceAtLeast(1)>if(list.length()>4) 512 else 1024)
                o.inSampleSize=o.inSampleSize.coerceAtLeast(1)*2
            o.inJustDecodeBounds=false
            o.inPreferredConfig=Bitmap.Config.ARGB_8888
            val image=checkNotNull(BitmapFactory.decodeByteArray(data,0,data.size,o))
            if(image.config==Bitmap.Config.ARGB_8888) image else image.copy(Bitmap.Config.ARGB_8888,false)
        }
    }
    fun motion(group:String,ids:List<String>):Motion?=runCatching {
        val arr=refs.getJSONObject("Motions").getJSONArray(group)
        val body=JSONObject(file(arr.getJSONObject((0 until arr.length()).random()).getString("File")).decodeToString())
        val list=body.getJSONArray("Curves")
        val curves=mutableMapOf<Int,FloatArray>()
        for(i in 0 until min(512,list.length())){
            val c=list.getJSONObject(i)
            if(c.optString("Target")!="Parameter")continue
            val k=ids.indexOf(c.getString("Id"))
            if(k<0)continue
            val a=c.getJSONArray("Segments")
            if(a.length() in 2..12000) curves[k]=FloatArray(a.length()){ a.getDouble(it).toFloat() }
        }
        Motion(body.getJSONObject("Meta").getDouble("Duration").toFloat().coerceIn(.2f,60f),curves)
    }.getOrNull()
}

internal class Motion(val duration:Float,private val curves:Map<Int,FloatArray>){
    fun apply(values:FloatArray,time:Float){
        for((k,s) in curves) values[k]=sample(s,time)
    }
    private fun sample(s:FloatArray,t:Float):Float{
        var i=2
        while(i+2<s.size){
            val type=s[i].toInt()
            val end=i+if(type==1) 6 else 2
            if(end>=s.size)break
            if(t<=s[end-1]){
                val x=((t-s[i-2])/(s[end-1]-s[i-2]).coerceAtLeast(.0001f)).coerceIn(0f,1f)
                val a=s[i-1];val b=s[end]
                if(type==1){
                    fun cubic(x:Float,j:Int):Float{
                        val y=1-x
                        return y*y*y*s[i-2+j]+3*y*y*x*s[i+1+j]+3*y*x*x*s[i+3+j]+x*x*x*s[end-1+j]
                    }
                    var lo=0f;var hi=1f
                    repeat(10){val mid=(lo+hi)/2;if(cubic(mid,0)<t)lo=mid else hi=mid}
                    return cubic((lo+hi)/2,1)
                }
                return when(type){2->a;3->b;else->a+(b-a)*x}
            }
            i=end+1
        }
        return s[i-1]
    }
}

/** No IME or network permissions. Only a read-only archive descriptor, frame callback and motion names. */
class PetRenderer:Service(){
    private external fun openModel(data:ByteArray,images:Array<Bitmap>):Long
    private external fun frame(model:Long,values:FloatArray,bitmap:Bitmap)
    private external fun parameters(model:Long):Array<String>
    private external fun closeModel(model:Long)
    private val thread=HandlerThread("FuxiPet")
    private lateinit var h:Handler
    private lateinit var ipc:Messenger
    private var model=0L
    private var target:Messenger?=null
    private var generation=0
    private var pack:PetPack?=null
    private var ids=emptyList<String>()
    private var params=FloatArray(0)
    private var motion:Motion?=null
    private var start=0L
    private var hello=false
    private val image by lazy { Bitmap.createBitmap(240,240,Bitmap.Config.ARGB_8888) }
    private fun stop(){
        h.removeCallbacks(tick)
        if(model!=0L)closeModel(model)
        model=0;target=null;pack=null;motion=null
    }
    private fun play(name:String){
        val p=pack ?: return
        hello=name=="@hello"
        val group=when(name){
            "@hello"->p.groups.firstOrNull { it.contains("greet",true)||it.contains("tap",true)||it.contains("hello",true) } ?: p.groups.firstOrNull{ !it.equals("Idle",true) }
            ""->p.groups.firstOrNull { it.equals("Idle",true) }
            else->name
        }
        motion=group?.let { p.motion(it,ids) }
        start=SystemClock.uptimeMillis()
    }
    private val tick=object:Runnable {
        override fun run(){
            val receiver=target ?: return
            if(model==0L)return
            val t=SystemClock.uptimeMillis()/1000.0
            var dt=(SystemClock.uptimeMillis()-start)/1000f
            if(dt>(motion?.duration ?: 3f)){play("");dt=0f}
            params.fill(Float.NaN)
            fun put(name:String,x:Float){val i=ids.indexOf(name);if(i>=0)params[i]=x}
            val eye=((t%4.2-.19).absoluteValue*9).toFloat().coerceIn(0f,1f)
            put("ParamEyeLOpen",eye);put("ParamEyeROpen",eye)
            put("ParamBreath",(.5+.5*sin(t*2.3)).toFloat())
            put("ParamAngleX",(12*sin(t*1.5)).toFloat())
            put("ParamAngleZ",(if(hello)18*sin(dt*7.0) else 5*sin(t*2)).toFloat())
            if(hello)put("ParamMouthOpenY",abs(sin(dt*9f))*.65f)
            motion?.apply(params,dt)
            frame(model,params,image)
            // Only one frame in flight. The view requests another after presenting this one.
            try {
                receiver.send(Message.obtain(null,5,generation,0).apply {
                    data=Bundle().apply { putParcelable("frame",image) }
                })
            }catch(_:RemoteException){ stop() }
        }
    }
    override fun onCreate(){
        super.onCreate()
        System.loadLibrary("fuxipet")
        thread.start()
        h=Handler(thread.looper){ msg ->
            try{
                when(msg.what){
                    1->{
                        stop()
                        target=msg.replyTo
                        generation=msg.arg1
                        val fd=checkNotNull(msg.data.getParcelable<ParcelFileDescriptor>("model"))
                        val p=ParcelFileDescriptor.AutoCloseInputStream(fd).use { PetPack(it) }
                        pack=p
                        val images=p.textures()
                        model=openModel(p.moc(),images)
                        images.forEach { it.recycle() }
                        check(model!=0L)
                        ids=parameters(model).toList()
                        params=FloatArray(ids.size)
                        play("")
                        h.post(tick)
                    }
                    2->play(msg.data.getString("motion").orEmpty())
                    3->stop()
                    6->if(msg.arg1==generation)h.post(tick)
                }
            }catch(_:Exception){stop();runCatching { msg.replyTo?.send(Message.obtain(null,4,msg.arg1,0)) }}
            true
        }
        ipc=Messenger(h)
    }
    override fun onBind(intent:Intent)=ipc.binder
    override fun onDestroy(){h.post { stop();thread.quitSafely() };super.onDestroy()}
}
