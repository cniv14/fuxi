package cn.fuxi.input.fuxi

import kotlin.math.*

/** Vertices on a unit hypersphere. Nearest neighbours are exactly the edges of each regular solid. */
internal class SolidMesh(val id:String){
    companion object {
        val choices=linkedMapOf("cube4" to "四维超立方体","solid6" to "正六面体","solid8" to "正八面体",
            "solid12" to "正十二面体","solid20" to "正二十面体")
    }
    val vertices=mutableListOf<DoubleArray>()
    val edges=mutableListOf<Pair<Int,Int>>()
    val projected:Array<FloatArray>
    init {
        val phi=(1+sqrt(5.0))/2
        val signs=doubleArrayOf(-1.0,1.0)
        fun add(x:Double,y:Double,z:Double,w:Double=0.0){
            val length=sqrt(x*x+y*y+z*z+w*w)
            vertices+=doubleArrayOf(x/length,y/length,z/length,w/length)
        }
        fun cyclic(y:Double,z:Double){
            add(0.0,y,z);add(z,0.0,y);add(y,z,0.0)
        }
        for(a in signs){
            if(id=="solid8")cyclic(a,0.0)
            for(b in signs){
                if(id=="solid12")cyclic(a/phi,b*phi)
                if(id=="solid20")cyclic(a,b*phi)
                for(c in signs)when(id){
                    "solid6","solid12"->add(a,b,c)
                    "cube4"->for(d in signs)add(a,b,c,d)
                }
            }
        }
        require(vertices.isNotEmpty())
        fun distance(i:Int,j:Int)=(0..3).sumOf { val v=vertices[i][it]-vertices[j][it];v*v }
        val nearest=(1 until vertices.size).minOf { distance(0,it) }
        for(i in vertices.indices)for(j in 0 until i)
            if(abs(distance(i,j)-nearest)<1e-7) edges+=i to j
        projected=Array(vertices.size){FloatArray(3)}
    }
    fun project(time:Double,dx:Float,dy:Float,size:Float){
        val a=time*.38+dx+.47;val b=time*.23+dy+.38
        val ca=cos(a);val sa=sin(a);val cb=cos(b);val sb=sin(b)
        val cw=if(id=="cube4")cos(time*.61) else 1.0
        val sw=if(id=="cube4")sin(time*.61) else 0.0
        for(i in vertices.indices){
            val v=vertices[i]
            val x=v[0]*cw-v[3]*sw
            val w=v[0]*sw+v[3]*cw
            val z=sa*x+ca*v[2]
            val depth=z*cb+v[1]*sb
            val scale=size*(if(id=="cube4").365 else .41)/(1-w*.48-depth*.19)
            val point=projected[i]
            point[0]=((ca*x-sa*v[2])*scale).toFloat()
            point[1]=((v[1]*cb-z*sb)*scale).toFloat()
            point[2]=depth.toFloat()
        }
    }
}
