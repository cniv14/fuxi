package cn.fuxi.input.fuxi

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.media.*
import android.os.SystemClock
import android.view.View
import java.io.*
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

internal fun Context.hasOfflineSpeech():Boolean {
    if(!FuxiPrefs(this).flag("plugin_voice",true))return false
    val owner=packageManager.resolveContentProvider("cn.fuxi.voice.asr",0)?.packageName ?: return false
    return owner=="cn.fuxi.voice" && packageManager.checkSignatures(packageName,owner)==PackageManager.SIGNATURE_MATCH
}

internal fun Context.offlineSpeech(data:ByteArray):String {
    check(hasOfflineSpeech()) { "请安装离线语音插件 1.1" }
    val uri=android.net.Uri.parse("content://cn.fuxi.voice.asr/pcm16")
    return requireNotNull(contentResolver.openFileDescriptor(uri,"rw")).use { fd ->
        val out=DataOutputStream(FileOutputStream(fd.fileDescriptor))
        val input=DataInputStream(FileInputStream(fd.fileDescriptor))
        out.writeInt(data.size)
        out.write(data)
        val size=input.readInt()
        check(size in 0..65536)
        ByteArray(size).also { input.readFully(it) }.decodeToString()
    }
}

internal class VoiceInput {
    @Volatile var stopped=false
    suspend fun record(wave:SignalView):ByteArray=withContext(Dispatchers.IO) {
        val buf=ByteArray(3200)
        val size=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
        if(wave.context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
            error("麦克风权限已关闭，请重新授权")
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
}
