package cn.fuxi.input.fuxi
import kotlin.math.abs

fun main(){
    val arrivals=mutableListOf<Int>()
    for(cm in listOf(2,12,30)){
        val v=WaterVolume(56,36,cm)
        v.impulse(28,18)
        var arrival=180
        var peak=0f
        repeat(180){t->
            v.step()
            if(abs(v.sample(40,18))>.0005f && arrival==180)arrival=t
            for(y in 0 until 36)for(x in 0 until 56){
                val a=v.sample(x,y)
                check(a.isFinite() && abs(a)<3f)
                peak=maxOf(abs(a),peak)
            }
        }
        check(v.left==0 && v.sample(28,18)==0f && arrival<180)
        arrivals.add(arrival)
        repeat(360){
            v.impulse(0,0,.5f);v.impulse(55,35,.5f)
            v.step()
            check(abs(v.sample(0,0))<5 && abs(v.sample(55,35))<5)
        }
        v.clear()
        check(v.subsurface(55,35)==0f)
        v.trail(1,18,54,18)
        check((6..50).all{abs(v.sample(it,18))>1e-6f})
        repeat(30){v.step()}
        check(v.sample(28,18).isFinite())
        v.clear()
        v.trail(4,4,4,4)
        check(v.left==0)
        println("depth=$cm layers=${v.layers} arrival=$arrival peak=$peak")
    }
    for(duration in 1..5){
        val v=WaterVolume(112,64,30,duration)
        v.impulse(0,0,1.8f)
        check(v.visibleRight<10 && v.visibleBottom<10)
        v.trail(0,0,111,63,1.8f)
        repeat(duration*60){
            check(v.left>0)
            check(v.refracted(-7f,-7f).isFinite() && v.refracted(118f,70f).isFinite())
            check(abs(v.refracted(5f,4f)-v.subsurface(5,4))<1e-6f)
            v.step()
        }
        check(v.left==0)
    }
    check(arrivals.first()>arrivals.last())
}
