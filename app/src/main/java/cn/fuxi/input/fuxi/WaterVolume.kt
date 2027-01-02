package cn.fuxi.input.fuxi

import kotlin.math.*

// Finite-depth damped wave volume. z=0 is the free surface; the lower
// layers and the outer collar absorb pressure instead of reflecting it.
internal class WaterVolume(val width:Int=112,val height:Int=64,depthCm:Int=12){
    private val pad=10
    private val stride=width+2*pad
    private val plane=stride*(height+2*pad)
    private val depth=depthCm.coerceIn(2,30)
    val layers=5+(depth+1)/2
    private val origin=pad*(stride+1)
    private var field=FloatArray(plane*layers)
    private var past=FloatArray(field.size)
    // Finite-depth dispersion at a representative ripple wavelength.
    // Bound the sum of squared Courant numbers on the explicit grid.
    private val horizontal=.11f+.245f*tanh(depth/12f)
    private val vertical=.16f
    private val damping=FloatArray(plane){i->
        val x=i%stride
        val y=i/stride
        val edge=min(min(x,stride-1-x),min(y,height+2*pad-1-y))
        val collar=(1-edge.toFloat()/pad).coerceAtLeast(0f)
        .009f+.042f/depth+.63f*collar*collar
    }
    private val bed=FloatArray(layers){z->
        val fraction=(1f-(layers-1-z)/4f).coerceAtLeast(0f)
        .54f*fraction*fraction
    }
    var left=0
        private set
    fun clear(){field.fill(0f);past.fill(0f);left=0}
    fun impulse(x:Int,y:Int,strength:Float=1f){
        val at=origin+y.coerceIn(0,height-1)*stride+x.coerceIn(0,width-1)
        // A displaced rim around the depression keeps the mean level stable.
        for(z in 0..2)for(j in -5..5)for(i in -5..5){
            val r=(i*i+j*j)*.24f
            val push=(r-1f)*exp(-r)*strength*.46f/(1+z*z)
            val k=at+z*plane+j*stride+i
            field[k]=(field[k]+push).coerceIn(-1.6f,1.6f)
            past[k]=(past[k]+push*.68f).coerceIn(-1.6f,1.6f)
        }
        left=180
    }
    fun step(){
        if(left==0)return
        if(--left==0){clear();return}
        val a=field;val b=past
        for(z in 0 until layers-1){
            val base=z*plane
            val above=if(z==0)0 else plane
            val drag=bed[z]
            for(y in 1 until height+2*pad-1){
                val start=base+y*stride
                for(i in start+1 until start+stride-1){
                    val h=a[i]
                    val lap=a[i-1]+a[i+1]+a[i-stride]+a[i+stride]-4*h
                    val pressure=a[i-above]+a[i+plane]-2*h
                    val g=damping[i-base]+drag
                    b[i]=(2*h-(1-g)*b[i]+horizontal*lap+vertical*pressure)/(1+g)
                }
            }
        }
        field=b;past=a
    }
    fun sample(x:Int,y:Int)=field[origin+y*stride+x]
    fun subsurface(x:Int,y:Int)=field[origin+2*plane+y*stride+x]
}
