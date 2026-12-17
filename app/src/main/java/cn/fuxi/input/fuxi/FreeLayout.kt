package cn.fuxi.input.fuxi

import kotlin.math.abs
import kotlin.math.roundToInt

// Fractions of the page, independent of screen orientation or keyboard height.
internal const val PLANE=10000
internal data class KeyBox(val x:Int,val y:Int,val w:Int,val h:Int) {
    init { require(w in 1..PLANE && h in 1..PLANE && x in 0..PLANE-w && y in 0..PLANE-h) }
    fun slot(i:Int,width:Int,height:Int):Slot {
        fun px(n:Int,size:Int)=(n.toDouble()*size/PLANE).roundToInt()
        return Slot(Position(0,i),px(x,width),px(y,height),px(x+w,width),px(y+h,height))
    }
    fun move(left:Int,top:Int)=copy(x=left.coerceIn(0,PLANE-w),y=top.coerceIn(0,PLANE-h))
    fun resize(width:Int,height:Int)=copy(w=width.coerceIn(minOf(220,PLANE-x),PLANE-x),
        h=height.coerceIn(minOf(300,PLANE-y),PLANE-y))
    fun intersects(b:KeyBox)=x<b.x+b.w && x+w>b.x && y<b.y+b.h && y+h>b.y
}

internal fun KeyPage.free():KeyPage {
    if(boxes!=null) return this
    val keys=rows.flatMap { it.keys }
    val bounds=slots(PLANE,PLANE).map { KeyBox(it.left,it.top,it.right-it.left,it.bottom-it.top) }
    return KeyPage(listOf(KeyRow(keys)),bounds)
}
internal fun KeyPage.grid():KeyPage {
    val bounds=boxes ?: return this
    val keys=rows.single().keys
    val bands=mutableListOf<MutableList<Int>>()
    for(i in keys.indices.sortedBy { bounds[it].y+bounds[it].h/2 }) {
        val b=bounds[i]
        val band=bands.lastOrNull()
        val ref=band?.first()?.let { bounds[it] }
        if(ref==null || abs(ref.y+ref.h/2-b.y-b.h/2)>minOf(b.h,ref.h)*.42f) bands.add(mutableListOf(i))
        else band.add(i)
    }
    require(bands.size<=7 && bands.all { it.size<=14 }) { "此布局超出行列模式的容量，可继续自由编辑" }
    return KeyPage(bands.map { indexes ->
        KeyRow(indexes.sortedBy { bounds[it].x }.map { i ->
            keys[i].copy(before=0f,width=(bounds[i].w/1000f).coerceIn(.5f,8f))
        },weight=(indexes.map { bounds[it].h }.average()/2500f).toFloat().coerceIn(.5f,3f))
    })
}

internal fun KeyPage.box(index:Int,rect:KeyBox)=copy(boxes=requireNotNull(boxes).toMutableList().apply { set(index,rect) })

/** Snap edges and center lines against neighbours, never against row/column counts. */
internal fun KeyPage.dragBox(i:Int,dx:Int,dy:Int,resize:Boolean,tolX:Int,tolY:Int):KeyPage {
    val all=requireNotNull(boxes)
    val src=all[i]
    val rect=if(resize) src.resize(src.w+dx,src.h+dy) else src.move(src.x+dx,src.y+dy)
    if(tolX==0 && tolY==0) return box(i,rect)
    fun snap(horizontal:Boolean,tolerance:Int):Int {
        fun KeyBox.start()=if(horizontal) x else y
        fun KeyBox.length()=if(horizontal) w else h
        var shift=tolerance+1
        fun consider(line:Int) {
            val offset=line-rect.start()
            if(!resize && abs(offset)<abs(shift)) shift=offset
            if(!resize && abs(offset-rect.length()/2)<abs(shift)) shift=offset-rect.length()/2
            if(abs(offset-rect.length())<abs(shift)) shift=offset-rect.length()
        }
        consider(0); consider(PLANE/2); consider(PLANE)
        for(j in all.indices) if(j!=i) {
            val b=all[j]
            consider(b.start()); consider(b.start()+b.length()/2); consider(b.start()+b.length())
        }
        return if(abs(shift)<=tolerance) shift else 0
    }
    val sx=snap(true,tolX)
    val sy=snap(false,tolY)
    return box(i,if(resize) rect.resize(rect.w+sx,rect.h+sy) else rect.move(rect.x+sx,rect.y+sy))
}

internal fun KeyPage.insertFree(key:Key,at:KeyBox?=null):KeyPage {
    val list=requireNotNull(boxes)
    val value=at ?: KeyBox(0,0,1450,1950)
    val rect=if(at!=null) value.move(value.x+300,value.y+400)
        else (0..8).asSequence().flatMap { y -> (0..9).asSequence().map { x -> value.move(x*1000,y*1000) } }
            .firstOrNull { b -> list.none { it.intersects(b) } } ?: value.move(4275,4025)
    return KeyPage(listOf(KeyRow(rows.single().keys+key)),list+rect)
}

internal fun KeyPage.layer(i:Int,destination:Int?):KeyPage {
    val keys=rows.single().keys.toMutableList()
    val rects=requireNotNull(boxes).toMutableList()
    val k=keys.removeAt(i)
    val b=rects.removeAt(i)
    if(destination!=null) { keys.add(destination,k); rects.add(destination,b) }
    require(keys.isNotEmpty())
    return KeyPage(listOf(KeyRow(keys)),rects)
}
