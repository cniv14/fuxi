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
        println("depth=$cm layers=${v.layers} arrival=$arrival peak=$peak")
    }
    check(arrivals.first()>arrivals.last())
}
