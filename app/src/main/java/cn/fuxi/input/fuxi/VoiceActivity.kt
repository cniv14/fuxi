package cn.fuxi.input.fuxi

import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.media.*
import android.os.*
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import kotlin.math.*

internal class SignalView(context:Context):View(context) {
    private val prefs=FuxiPrefs(context)
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    private val animateSignal=prefs.flag("ai_motion")
    @Volatile var level=-1f
    override fun onDraw(canvas:Canvas) {
        val step=width/33f
        val phase=SystemClock.uptimeMillis()/240f
        val pulse=level
        brush.strokeWidth=step*.52f
        for(i in 1..32) {
            val factor=if(!animateSignal) .3f else if(pulse<0) .45f+.35f*sin(i*.33f-phase)
                else .07f+min(1f,pulse*4)*(.56f+.36f*sin(i*.72f+phase))
            val extent=height*.48f*factor*sin(i*PI.toFloat()/33f)
            brush.color=androidx.core.graphics.ColorUtils.blendARGB(prefs.color(4),prefs.color(2),i/46f)
            canvas.drawLine(i*step,height/2f-extent,i*step,height/2f+extent,brush)
        }
        if(animateSignal && isShown) postInvalidateDelayed(32)
    }
}

internal object VoiceResult {
    private var result:Triple<String,Long,String>?=null
    var changed:(()->Unit)?=null
    private val handler=Handler(Looper.getMainLooper())
    private val expire=Runnable { clear();changed?.invoke() }
    fun put(target:String,text:String) {
        handler.removeCallbacks(expire)
        handler.postDelayed(expire,120000)
        result=Triple(target,SystemClock.elapsedRealtime(),text)
        changed?.invoke()
    }
    fun clear() { handler.removeCallbacks(expire);result=null }
    fun get(target:String?):String? {
        val value=result ?: return null
        if(SystemClock.elapsedRealtime()-value.second>120000) { clear();return null }
        return value.third.takeIf { value.first==target }
    }
}

class VoiceActivity:ComponentActivity() {
    private val tools by lazy { WritingTools(this) }
    private val provider by lazy { tools.provider }
    private val prefs by lazy { FuxiPrefs(this) }
    private lateinit var label:TextView
    private lateinit var wave:SignalView
    private lateinit var button:Button
    @Volatile private var stopped=false
    private var recording:Job?=null
    private var busy=false
    private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if(it) record() else fail("需要麦克风权限才能开始录音")
    }
    private val local=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if(it.resultCode==Activity.RESULT_OK) complete(it.data?.getStringExtra("text").orEmpty()) else finish()
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setFinishOnTouchOutside(false)
        val layout=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(24),dp(20),dp(24),dp(18))
            background=KeyboardSkin(prefs).backdrop()
        }
        label=TextView(this).apply {
            setTextColor(prefs.color(2));textSize=17f; gravity=Gravity.CENTER
            text=SpeechProtocol.names[provider]+" · 语音输入"
        }
        wave=SignalView(this)
        button=Button(this)
        layout.addView(label)
        layout.addView(wave,LinearLayout.LayoutParams(-1,dp(74)))
        layout.addView(button)
        layout.addView(Button(this).apply { text="取消";setOnClickListener { stopped=true; recording?.cancel(); finish() } })
        setContentView(layout)
        window.setLayout(min(dp(420),resources.displayMetrics.widthPixels-dp(20)),WindowManager.LayoutParams.WRAP_CONTENT)
        if(provider==0) {
            if(savedInstanceState==null) {
                if(packageManager.checkSignatures(packageName,"cn.fuxi.voice")!=PackageManager.SIGNATURE_MATCH) {
                    fail("请先安装同签名的伏羲离线语音插件，或在设置中选择云端识别")
                } else try {
                    local.launch(Intent().setClassName("cn.fuxi.voice","cn.fuxi.voice.Listen")
                        .putExtra("motion",prefs.flag("ai_motion")).putExtra("accent",prefs.color(4)))
                } catch(_:ActivityNotFoundException) { fail("请安装伏羲离线语音插件") }
            }
        } else {
            button.text="开始录音"
            button.setOnClickListener { permission.launch(android.Manifest.permission.RECORD_AUDIO) }
            if(savedInstanceState==null) permission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    override fun onStop() {
        if(busy) { stopped=true;recording?.cancel();finish() }
        super.onStop()
    }
    private fun fail(reason:String) {
        busy=false
        wave.visibility=View.GONE
        label.text=reason
        button.isEnabled=true
        button.text="语音设置"
        button.setOnClickListener { startActivity(Intent(this,cn.fuxi.ControlCenter::class.java).putExtra("page",18));finish() }
    }
    private fun complete(value:String) {
        if(value.isBlank()) { fail("没有识别到语音");return }
        VoiceResult.put(intent.getStringExtra("target").orEmpty(),value.take(16000))
        finish()
    }
    private fun record() {
        if(busy) return
        busy=true;stopped=false
        label.text=SpeechProtocol.names[provider]+" · 正在录音"
        button.text="停止并识别"
        button.setOnClickListener { stopped=true;button.isEnabled=false }
        recording=lifecycleScope.launch {
            try {
                val data=withContext(Dispatchers.IO) {
                    val buf=ByteArray(3200)
                    val size=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
                    val recorder=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,maxOf(16000,size))
                    val out=ByteArrayOutputStream()
                    try {
                        recorder.startRecording()
                        check(recorder.recordingState==AudioRecord.RECORDSTATE_RECORDING) { "麦克风不可用" }
                        while(!stopped && out.size()<3840000) {
                            ensureActive()
                            val n=recorder.read(buf,0,minOf(buf.size,3840000-out.size()))
                            check(n>0) { "录音中断" }
                            out.write(buf,0,n)
                            var peak=0
                            for(i in 1 until n step 2) peak=maxOf(peak,abs(buf[i].toInt()))
                            wave.level=peak/128f
                        }
                    } finally { recorder.release() }
                    require(out.size()>=6400) { "录音太短" }
                    out.toByteArray()
                }
                button.isEnabled=false
                label.text="识别中 · "+SpeechProtocol.names[provider]
                wave.level=-1f
                complete(withContext(Dispatchers.IO) { tools.speech(provider,data) })
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) { fail(e.message ?: "识别失败") }
        }
    }
}
