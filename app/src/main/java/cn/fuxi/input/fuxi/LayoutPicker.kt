package cn.fuxi.input.fuxi

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

internal fun layoutChoices(context:Context,prefs:FuxiPrefs):List<Pair<String,CustomLayout>> {
    val options=CustomLayout.builtIns.toList().toMutableList()
    val presets=context.getSharedPreferences("keyboard_presets",Context.MODE_PRIVATE)
    for(name in presets.all.keys.sorted()) options+=name to CustomLayout.read(presets.getString(name,"").orEmpty())
    val previous=prefs.string("last_layout")
    if(previous.isNotEmpty()) {
        val last=CustomLayout.read(previous)
        if(options.none { it.second==last }) options+="上次自定义" to last
    }
    return options
}

internal fun useLayout(prefs:FuxiPrefs,layout:CustomLayout,options:List<Pair<String,CustomLayout>>) {
    val current=CustomLayout.read(prefs.string("key_layout"))
    if(current!=layout && options.none { it.second==current }) prefs.set("last_layout",current.encode())
    prefs.set("key_layout",layout.encode())
}

internal class LayoutPicker(context:Context,prefs:FuxiPrefs,current:CustomLayout,
    applyLayout:(CustomLayout)->Unit,exit:()->Unit):LinearLayout(context) {
    private val d=resources.displayMetrics.density
    private fun dp(n:Int)=(n*d+.5f).toInt()
    private val accent=prefs.color(4)
    private val ink=prefs.color(2)
    private fun tile(color:Int)=GradientDrawable().apply { setColor(color); cornerRadius=dp(12).toFloat() }
    init {
        orientation=VERTICAL
        background=tile(prefs.color(0))
        val options=layoutChoices(context,prefs)
        val bar=LinearLayout(context)
        fun control(s:String,action:()->Unit) {
            bar.addView(TextView(context).apply {
                text=s; textSize=14f; gravity=Gravity.CENTER
                setTextColor(accent); background=tile(prefs.color(3))
                setOnClickListener { action() }
            },LayoutParams(0,-1,1f).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) })
        }
        fun editor(create:Boolean) {
            context.startActivity(Intent(context,KeyboardEditor::class.java)
                .putExtra("new_layout",create).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        control("＋ 新建") { editor(true) }
        control("编辑布局") { editor(false) }
        control(if(prefs.flag("drag_spell",false)) "拼字 ✓" else "拼字") {
            prefs.set("drag_spell",!prefs.flag("drag_spell",false))
            exit()
        }
        control("返回",exit)
        addView(bar,LayoutParams(-1,dp(44)))
        val grid=GridLayout(context).apply { columnCount=2 }
        val cards=if(options.any { it.second==current }) options else listOf("当前布局" to current)+options
        for((name,layout) in cards) {
            val selected=layout==current
            val color=if(selected) accent else ink
            val card=LinearLayout(context).apply {
                orientation=HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
                background=tile(prefs.color(if(selected) 3 else 1)).apply { if(selected) setStroke(dp(1),accent) }
                setPadding(dp(9),dp(8),dp(8),dp(8))
                addView(object:View(context) {
                    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color=color }
                    override fun onDraw(canvas:Canvas) {
                        for(s in layout.letters.slots(width,height)) {
                            canvas.drawRoundRect(s.left+.55f*d,s.top+.65f*d,s.right-.55f*d,s.bottom-.65f*d,d,d,paint)
                        }
                    }
                },LayoutParams(dp(54),dp(32)))
                addView(TextView(context).apply {
                    text=(if(selected) "✓ " else "")+name
                    gravity=Gravity.CENTER; textSize=13f; setTextColor(color); maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                },LayoutParams(0,-1,1f))
                setOnClickListener {
                    useLayout(prefs,layout,options)
                    applyLayout(layout)
                }
            }
            grid.addView(card,GridLayout.LayoutParams().apply {
                columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f)
                width=0; height=dp(68); setMargins(dp(4),dp(4),dp(4),dp(4))
            })
        }
        addView(ScrollView(context).apply { addView(grid) },LayoutParams(-1,0,1f))
    }
}
