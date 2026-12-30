package cn.fuxi.input.fuxi

import android.media.AudioAttributes
import android.os.*
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View

private var nextTap=0L
private val soundUsage by lazy {
    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
}

// UI thread only. No page, timer or theme may dispatch a vibration.
@Suppress("DEPRECATION")
internal fun View.keyFeedback(kind:Int){
    val prefs=context.getSharedPreferences("fuxi",0)
    if(!prefs.getBoolean("haptics",true))return
    if(!prefs.getBoolean("tap_custom",false) || Build.VERSION.SDK_INT<26){
        performHapticFeedback(kind)
        return
    }
    val now=SystemClock.elapsedRealtime()
    if(now<nextTap || !isHapticFeedbackEnabled || !isShown || windowVisibility!=View.VISIBLE)return
    nextTap=now+60
    runCatching {
        if(Settings.System.getInt(context.contentResolver,Settings.System.HAPTIC_FEEDBACK_ENABLED,0)!=1 ||
            context.getSystemService(PowerManager::class.java)?.isPowerSaveMode!=false)return
        val motor=context.getSystemService(Vibrator::class.java) ?: return
        if(!motor.hasVibrator())return
        val ms=prefs.getInt("tap_ms",12).coerceIn(4,40)
        val strength=prefs.getInt("tap_strength",55).coerceIn(1,100)
        val scale=when(kind){
            HapticFeedbackConstants.CLOCK_TICK -> 65
            HapticFeedbackConstants.LONG_PRESS -> 125
            else -> 100
        }
        val amplitude=if(motor.hasAmplitudeControl())(strength*scale*255/10000).coerceIn(1,255)
            else VibrationEffect.DEFAULT_AMPLITUDE
        motor.vibrate(VibrationEffect.createOneShot((ms*scale/100).coerceIn(4,40).toLong(),amplitude),soundUsage)
    }.onFailure { performHapticFeedback(kind) }
}
