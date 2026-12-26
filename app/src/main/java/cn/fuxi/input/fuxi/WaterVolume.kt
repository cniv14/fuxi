package cn.fuxi.input.fuxi

import kotlin.math.*

// Scalar wave equation in a finite water volume. Only the middle slice is lit.
// An absorbing collar beyond the visible surface attenuates outgoing waves.
internal class WaterVolume(val width:Int=112,val height:Int=64){
    private val pad=10
    private val stride=width+2*pad
    private val plane=stride*(height+2*pad)
    private val depth=15
    private val center=depth/2*plane+pad*(stride+1)
    private var field=FloatArray(plane*depth)
    private var past=FloatArray(field.size)
    private val loss=FloatArray(field.size){ i ->
        val x=i%stride
        val y=i%plane/stride
        val z=i/plane
        val edge=min(min(x,stride-1-x),min(y,height+2*pad-1-y))
        val xy=(1-edge.toFloat()/pad).coerceAtLeast(0f)
        val vertical=(1-min(z,depth-1-z)/6f).coerceAtLeast(0f)
        .012f+.64f*(xy*xy+vertical*vertical)
    }
    var left=0
        private set
    fun clear(){field.fill(0f);past.fill(0f);left=0}
    fun impulse(x:Int,y:Int){
        val at=center+y.coerceIn(0,height-1)*stride+x.coerceIn(0,width-1)
        for(z in -2..2)for(j in -3..3)for(i in -3..3){
            val k=at+z*plane+j*stride+i
            field[k]=(field[k]+max(0,10-i*i-j*j-2*z*z)*.047f).coerceAtMost(2f)
        }
        left=210
    }
    fun step(){
        if(left==0)return
        if(--left==0){clear();return}
        val a=field;val b=past
        // Courant number 0.5 < 1/sqrt(3). Damping acts on velocity.
        for(z in 1 until depth-1)for(y in 1 until height+2*pad-1){
            val start=z*plane+y*stride
            for(i in start+1 until start+stride-1){
                val lap=a[i-1]+a[i+1]+a[i-stride]+a[i+stride]+a[i-plane]+a[i+plane]-6*a[i]
                val g=loss[i]
                b[i]=(2*a[i]-(1-g)*b[i]+.25f*lap)/(1+g)
            }
        }
        field=b;past=a
    }
    fun sample(x:Int,y:Int)=field[center+y*stride+x]
}
