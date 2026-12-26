package cn.fuxi.input.fuxi

import kotlin.math.*

/** Share immutable topology across previews and input sessions. Projection buffers are per view. */
internal class SolidMesh(val id:String){
    companion object {
        val choices=linkedMapOf("cube4" to "四维超立方体","solid6" to "正六面体",
            "solid8" to "正八面体胞 · 正二十四胞体","solid12" to "正十二面体胞 · 正一百二十胞体",
            "solid20" to "正二十面体顶点图 · 正六百胞体","solid4" to "正四面体胞 · 正五胞体")
        private val cache:Map<String,Lazy<Pair<List<DoubleArray>,List<Pair<Int,Int>>>>> = choices.keys.associateWith { id -> lazy { topology(id) } }
        private fun topology(id:String):Pair<List<DoubleArray>,List<Pair<Int,Int>>> {
            val points=mutableListOf<DoubleArray>()
            val signs=doubleArrayOf(-1.0,1.0)
            fun add(vararg p:Double){
                val norm=sqrt(p.sumOf { it*it })
                points+=DoubleArray(4){p[it]/norm}
            }
            when(id){
                "solid4" -> {
                    add(0.0,0.0,0.0,1.0)
                    for(a in signs)for(b in signs)add(a,b,a*b,-1/sqrt(5.0))
                }
                "solid8" -> for(i in 0..3)for(j in 0 until i)for(a in signs)for(b in signs)
                    add(*DoubleArray(4){when(it){i->a;j->b;else->0.0}})
                "solid12" -> {
                    // The dual vertices are the normalized centres of the 600 tetrahedral cells.
                    val (v,e)=cache.getValue("solid20").value
                    val adjacent=Array(v.size){BooleanArray(v.size)}
                    for((i,j) in e)adjacent[i][j]=true
                    for((i,j) in e)for(k in 0 until j)if(adjacent[i][k] && adjacent[j][k])
                        for(l in 0 until k)if(adjacent[i][l] && adjacent[j][l] && adjacent[k][l])
                            add(*DoubleArray(4){v[i][it]+v[j][it]+v[k][it]+v[l][it]})
                }
                else -> {
                    for(a in signs)for(b in signs)for(c in signs)
                        if(id=="solid6")add(a,b,c,0.0) else for(d in signs)add(a,b,c,d)
                    if(id=="solid20"){
                        for(i in 0..3)for(a in signs)add(*DoubleArray(4){if(it==i)a else 0.0})
                        val phi=(1+sqrt(5.0))/2
                        // 96 even permutations of signed golden-ratio coordinates.
                        for(i in 0..3)for(j in 0..3)for(k in 0..3){
                            if(i==j || i==k || j==k)continue
                            val order=intArrayOf(i,j,k,6-i-j-k)
                            val inversions=order.indices.sumOf { x -> (0 until x).count { order[it]>order[x] } }
                            if(inversions%2!=0)continue
                            for(a in signs)for(b in signs)for(c in signs){
                                val values=doubleArrayOf(0.0,a,b*phi,c/phi)
                                add(*DoubleArray(4){values[order[it]]})
                            }
                        }
                    }
                }
            }
            fun distance(i:Int,j:Int):Double {
                var sum=0.0
                for(axis in 0..3){val delta=points[i][axis]-points[j][axis];sum+=delta*delta}
                return sum
            }
            val nearest=(1 until points.size).minOf { distance(0,it) }
            val edges=mutableListOf<Pair<Int,Int>>()
            for(i in points.indices)for(j in 0 until i)
                if(abs(distance(i,j)-nearest)<1e-7)edges+=i to j
            return points to edges
        }
    }
    private val mesh=cache.getValue(id).value
    val vertices=mesh.first
    val edges=mesh.second
    val projected=Array(vertices.size){FloatArray(3)}
    val lines=FloatArray(edges.size*4)
    fun project(time:Double,size:Float){
        val t=time*.42
        val ca=cos(t);val sa=sin(t);val cb=cos(t*.71);val sb=sin(t*.71)
        for(i in vertices.indices){
            val (x,y,z,w)=vertices[i]
            val u=x*ca-w*sa
            val v=y*cb-z*sb
            val q=y*sb+z*cb
            val out=projected[i]
            val legacy=id=="cube4" || id=="solid6"
            val scale=if(legacy) size*.34*1.75/(1.75-x*sa-w*ca)*2/(2-q)
                else size*.35/(1-(x*sa+w*ca)/2.5-(u*sb+q*cb)/3)
            out[0]=((u*cb-q*sb)*scale).toFloat()
            out[1]=(v*scale).toFloat()
            out[2]=(scale*.5).toFloat()
        }
        var offset=0
        for((i,j) in edges){
            lines[offset++]=projected[i][0];lines[offset++]=projected[i][1]
            lines[offset++]=projected[j][0];lines[offset++]=projected[j][1]
        }
    }
}
