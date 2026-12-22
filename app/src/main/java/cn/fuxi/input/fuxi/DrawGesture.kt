package cn.fuxi.input.fuxi

import kotlin.math.*

internal enum class DrawGesture(val title:String,val default:String) {
    Circle("○  圆形","Voice"), Triangle("△  三角形","Polish"), Box("□  方框","Clipboard");
    val pref get()="draw_$name"
    companion object {
        val actions=linkedMapOf("" to "不绑定","Voice" to "语音输入","Polish" to "AI 润色",
            "Clipboard" to "剪贴板","Phrases" to "常用语","Edit" to "编辑","Emoji" to "表情",
            "符号" to "符号","Layouts" to "切换布局","language" to "切换中英","Undo" to "撤销")
    }
}

/** Work in dp. Simplify the closed path starting at its diameter, independent of winding/start point. */
internal class DrawStroke {
    private data class P(val x:Float,val y:Float) {
        fun distance(b:P)=hypot(x-b.x,y-b.y)
        fun cross(b:P)=x*b.y-y*b.x
    }
    private val points=ArrayList<P>()
    private var length=0f
    fun clear() { points.clear(); length=0f }
    fun add(x:Float,y:Float) {
        if(points.size>=512) return
        val p=P(x,y)
        if(points.isNotEmpty()) {
            val step=p.distance(points.last())
            if(step<2) return
            length+=step
        }
        points.add(p)
    }
    fun bent()=length>75 && length-points.first().distance(points.last())>18
    fun recognize(minSize:Int):DrawGesture? {
        if(points.size !in 5..511) return null
        val w=points.maxOf { it.x }-points.minOf { it.x }
        val h=points.maxOf { it.y }-points.minOf { it.y }
        val size=min(w,h)
        val gap=points.first().distance(points.last())
        if(size<minSize || max(w,h)>size*2.15f || gap>size*.36f) return null
        var area=0f
        for(i in points.indices) area+=points[i].cross(points[(i+1)%points.size])
        area=abs(area)/2
        if(area<w*h*.32f || 4*PI*area/(length+gap).pow(2)<.39) return null
        fun opposite(i:Int)=points.indices.maxBy { points[i].distance(points[it]) }
        val a=opposite(0)
        val b=opposite(a)
        fun edges(i:Int,j:Int,depth:Int):Int {
            val u=points[i]
            val v=points[j]
            var best=size*.085f*u.distance(v)
            var pivot=-1
            var k=(i+1)%points.size
            while(k!=j) {
                val p=points[k]
                val delta=abs((v.x-u.x)*(p.y-u.y)-(v.y-u.y)*(p.x-u.x))
                if(delta>best) { best=delta;pivot=k }
                k=(k+1)%points.size
            }
            if(pivot<0 || depth==0) return 1
            return edges(i,pivot,depth-1)+edges(pivot,j,depth-1)
        }
        return when(edges(a,b,5)+edges(b,a,5)) {
            3 -> DrawGesture.Triangle
            4 -> DrawGesture.Box
            in 5..10 -> if(area>w*h*.56f) DrawGesture.Circle else null
            else -> null
        }
    }
}
