package cn.fuxi.input.fuxi

import kotlin.math.sin

internal fun keyPulse(mode:Int,t:Float):Float {
    if(t<=0f || t>=1f)return 0f
    val decay=(1f-t)*(1f-t)
    return when(mode){
        2 -> sin(t*15f)*decay*1.2f
        3 -> sin(t*9f)*decay*.65f
        else -> 0f
    }
}
