package cn.fuxi.input.fuxi

import kotlin.math.*

// Finite-depth damped wave volume. z=0 is the free surface; the lower
// layers and the outer collar absorb pressure instead of reflecting it.
internal class WaterVolume(val width:Int=112,val height:Int=64,depthCm:Int=12,seconds:Int=3){
    val duration=seconds.coerceIn(1,5)*60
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
        (.009f+.042f/depth)*(180f/duration)+.63f*collar*collar
    }
    // Four drag profiles suffice for all depths. Rearranging the damped
    // update around the previous value removes a division per cell per tick.
    private val inverse=Array(4){profile->
        val drag=.54f*profile*profile/16f
        FloatArray(plane){1f/(1f+(damping[it]+drag))}
    }
    // A stencil advances by at most one cell per tick. Outside this
    // expanding box both time slices are exactly zero, even for multiple taps.
    private var x0=stride
    private var y0=height+2*pad
    private var x1=0
    private var y1=0
    private var z1=0
    private val kernel=FloatArray(121){index->
        val x=index%11-5
        val y=index/11-5
        val r=(x*x+y*y)*.24f
        (r-1f)*exp(-r)*.46f
    }
    val visibleLeft get()=max(0,x0-pad-1)
    val visibleRight get()=min(width-1,x1-pad+1)
    val visibleTop get()=max(0,y0-pad-1)
    val visibleBottom get()=min(height-1,y1-pad+1)
    var left=0
        private set
    fun clear(){
        field.fill(0f);past.fill(0f);left=0
        x0=stride;y0=height+2*pad;x1=0;y1=0;z1=0
    }
    fun trail(fromX:Int,fromY:Int,toX:Int,toY:Int,strength:Float=1f){
        val dx=toX-fromX
        val dy=toY-fromY
        val distance=sqrt((dx*dx+dy*dy).toFloat())
        if(distance<1f)return
        val steps=ceil(distance/1.5f).toInt().coerceIn(1,24)
        val force=(distance*.105f/steps).coerceAtMost(.23f)*strength
        for(i in 1..steps){
            val t=i.toFloat()/steps
            impulse((fromX+t*dx).roundToInt(),(fromY+t*dy).roundToInt(),force)
        }
    }
    fun impulse(x:Int,y:Int,strength:Float=1f){
        val cx=x.coerceIn(0,width-1)+pad
        val cy=y.coerceIn(0,height-1)+pad
        x0=min(x0,cx-5);x1=max(x1,cx+5)
        y0=min(y0,cy-5);y1=max(y1,cy+5)
        z1=max(z1,2)
        val at=cy*stride+cx
        // A displaced rim around the depression keeps the mean level stable.
        for(z in 0..2)for(j in -5..5)for(i in -5..5){
            val push=kernel[(j+5)*11+i+5]*strength/(1+z*z)
            val k=at+z*plane+j*stride+i
            field[k]=(field[k]+push).coerceIn(-1.6f,1.6f)
            past[k]=(past[k]+push*.68f).coerceIn(-1.6f,1.6f)
        }
        left=duration
    }
    fun step(){
        if(left==0)return
        if(--left==0){clear();return}
        val a=field;val b=past
        x0=max(1,x0-1);x1=min(stride-2,x1+1)
        y0=max(1,y0-1);y1=min(height+2*pad-2,y1+1)
        z1=min(layers-2,z1+1)
        for(z in 0..z1){
            val base=z*plane
            val above=if(z==0)0 else plane
            val scale=inverse[max(0,z+5-layers)]
            for(y in y0..y1){
                val start=base+y*stride
                for(i in start+x0..start+x1){
                    val h=a[i]
                    val lap=a[i-1]+a[i+1]+a[i-stride]+a[i+stride]-4*h
                    val pressure=a[i-above]+a[i+plane]-2*h
                    val old=b[i]
                    b[i]=old+(2*(h-old)+horizontal*lap+vertical*pressure)*scale[i-base]
                }
            }
        }
        field=b;past=a
    }
    fun sample(x:Int,y:Int)=field[origin+y*stride+x]
    // The optical displacement is bounded to seven cells inside the collar.
    fun refracted(x:Float,y:Float):Float{
        val i=floor(x).toInt()
        val j=floor(y).toInt()
        val t=x-i
        val u=y-j
        val k=origin+2*plane+j*stride+i
        val a=field[k]+(field[k+1]-field[k])*t
        val b=field[k+stride]+(field[k+stride+1]-field[k+stride])*t
        return a+(b-a)*u
    }
    fun subsurface(x:Int,y:Int)=field[origin+2*plane+y*stride+x]
}
