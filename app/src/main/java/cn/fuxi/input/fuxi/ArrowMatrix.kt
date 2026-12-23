package cn.fuxi.input.fuxi

import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*

/** Shift keeps the original touch stream, while a stationary release leaves a tappable grid. */
internal class ArrowMatrix(private val key:View,private val insert:(String)->Unit) {
    private val prefs=FuxiPrefs(key.context)
    private val d=key.resources.displayMetrics.density
    private val labels=listOf("↖","↑","↗","←","⇥","→","↙","↓","↘")
    private val grid=GridLayout(key.context).apply {
        rowCount=3;columnCount=3
        background=GradientDrawable().apply { setColor(prefs.color(0));cornerRadius=14*d }
    }
    private val size=(46*d).toInt()
    private val window=PopupWindow(grid,size*3,size*3,false).apply {
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        isOutsideTouchable=true
        elevation=6*d
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    private var selected=-1
    private var entered=false
    fun open() {
        labels.forEachIndexed { index,value ->
            grid.addView(TextView(key.context).apply {
                gravity=Gravity.CENTER
                text=value
                textSize=23f
                contentDescription=if(index==4) "制表符" else value
                setTextColor(prefs.color(2))
                setOnClickListener { choose(index) }
            },GridLayout.LayoutParams().apply { width=size;height=size })
        }
        val pos=IntArray(2)
        key.getLocationOnScreen(pos)
        val left=(pos[0]+key.width/2-size*3/2).coerceIn(0,(key.resources.displayMetrics.widthPixels-size*3).coerceAtLeast(0))
        window.isClippingEnabled=false
        try { window.showAsDropDown(key,left-pos[0],-key.height-size*3,Gravity.LEFT) }
        catch(_:WindowManager.BadTokenException) { return }
    }
    fun move(e:MotionEvent) {
        if(!window.isShowing || !grid.isLaidOut) return
        val pos=IntArray(2)
        grid.getLocationOnScreen(pos)
        val x=e.rawX-pos[0]
        val y=e.rawY-pos[1]
        val next=if(x>=0 && x<grid.width && y>=0 && y<grid.height) (y/size).toInt()*3+(x/size).toInt() else -1
        if(next==selected) return
        if(selected>=0) grid.getChildAt(selected).background=null
        selected=next
        if(next>=0) {
            entered=true
            grid.getChildAt(next).background=GradientDrawable().apply { setColor(prefs.color(3));cornerRadius=12*d }
            if(prefs.flag("haptics")) key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }
    private fun choose(i:Int) {
        close()
        insert(if(i==4) "\t" else labels[i])
    }
    fun release() { if(selected>=0) choose(selected) else if(entered) close() }
    fun close()=window.dismiss()
}
