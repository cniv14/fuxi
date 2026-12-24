package cn.fuxi.input.fuxi

/** Equal masses, G=1. Figure-eight initial conditions, kick/drift/kick integration. */
internal class ThreeBody {
    val xy=doubleArrayOf(-.97000436,.24308753,.97000436,-.24308753,0.0,0.0)
    private val v=doubleArrayOf(.466203685,.43236573,.466203685,.43236573,-.93240737,-.86473146)
    private fun kick(dt:Double) {
        for(i in 0..2 step 2) for(j in i+2..4 step 2) {
            val x=xy[j]-xy[i]
            val y=xy[j+1]-xy[i+1]
            val r2=maxOf(1e-10,x*x+y*y)
            val g=dt/(r2*kotlin.math.sqrt(r2))
            v[i]+=g*x; v[j]-=g*x
            v[i+1]+=g*y; v[j+1]-=g*y
        }
    }
    fun step() {
        val dt=1.0/480
        kick(dt/2)
        for(i in xy.indices) xy[i]+=v[i]*dt
        kick(dt/2)
    }
}
