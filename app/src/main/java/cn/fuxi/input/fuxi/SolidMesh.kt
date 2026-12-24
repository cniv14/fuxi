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
    fun project(time:Double,size:Float){
        val t=time*.42
        val ca=cos(t);val sa=sin(t);val cb=cos(t*.71);val sb=sin(t*.71)
        for(i in vertices.indices){
            val (x,y,z,w)=vertices[i]
            val u=x*ca-w*sa
            val v=y*cb-z*sb
            val q=y*sb+z*cb
            val scale=size*.34*1.75/(1.75-x*sa-w*ca)*2/(2-q)
            val out=projected[i]
            out[0]=((u*cb-q*sb)*scale).toFloat()
            out[1]=(v*scale).toFloat()
            out[2]=(scale*.5).toFloat()
        }
    }
}
