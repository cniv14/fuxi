package cn.fuxi

import java.text.SimpleDateFormat
import java.util.*

internal class Timeline {
    var period=0
    var metric=0
    private val anchor=Calendar.getInstance()
    private val iso=SimpleDateFormat("yyyy-MM-dd",Locale.US)
    fun today() { period=0; anchor.time=Date() }
    fun move(n:Int) {
        if(period==4) return
        anchor.set(Calendar.DAY_OF_MONTH,if(period>=2) 1 else anchor.get(Calendar.DAY_OF_MONTH))
        anchor.add(listOf(Calendar.DAY_OF_MONTH,Calendar.WEEK_OF_YEAR,Calendar.MONTH,Calendar.YEAR)[period],n)
        if(anchor.time.after(Date())) anchor.time=Date()
    }
    data class Range(val start:String,val end:String,val name:String,val labels:List<String>,val period:Int) {
        fun index(hour:String):Int = when(period) {
            0 -> hour.takeLast(2).toInt()
            1 -> labels.indexOf(hour.substring(5,10))
            2 -> hour.substring(8,10).toInt()-1
            3 -> hour.substring(5,7).toInt()-1
            else -> labels.indexOf(hour.take(4))
        }
    }
    fun range():Range {
        val d=anchor.clone() as Calendar
        if(period==1) d.add(Calendar.DATE,-((d.get(Calendar.DAY_OF_WEEK)+5)%7))
        if(period>=2) d.set(Calendar.DAY_OF_MONTH,1)
        if(period>=3) d.set(Calendar.MONTH,0)
        val start=iso.format(d.time)
        val name=when(period) {
            0 -> start
            1 -> "$start 起一周"
            2 -> start.take(7)
            3 -> start.take(4)+" 年"
            else -> "所有记录"
        }
        val labels=when(period) {
            0 -> List(24) { "$it 时" }.also { d.add(Calendar.DATE,1) }
            1 -> List(7) { iso.format(d.time).takeLast(5).also { d.add(Calendar.DATE,1) } }
            2 -> List(d.getActualMaximum(Calendar.DAY_OF_MONTH)) { "${it+1} 日" }.also { d.add(Calendar.MONTH,1) }
            3 -> List(12) { "${it+1} 月" }.also { d.add(Calendar.YEAR,1) }
            else -> emptyList()
        }
        return if(period==4) Range("0000","9999",name,labels,period)
            else Range(start,iso.format(d.time),name,labels,period)
    }

    class Counts {
        val values=LongArray(6)
        fun add(row:List<String>) { values.indices.forEach { values[it]+=row[it+1].toLong() } }
        fun value(metric:Int):Double=when(metric) {
            0 -> values[0].toDouble()
            1 -> values[4]*60000.0/values[3].coerceAtLeast(1)
            2 -> values[1].toDouble()/values[0].coerceAtLeast(1)
            else -> values[3]/1000.0
        }
        fun text(metric:Int)=when(metric) {
            0 -> "${values[0]} 字"
            1 -> "%.1f 字/分".format(value(1))
            2 -> "%.2f 码/字".format(value(2))
            else -> "${values[3]/60000} 分 ${values[3]/1000%60} 秒"
        }
    }
}
