package cn.fuxi.input.fuxi

import android.content.Context
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.*

internal class HexPanel(context:Context,private val prefs:FuxiPrefs,
    private val insert:(String)->Unit,private val erase:()->Unit,private val exit:()->Unit):LinearLayout(context) {
    private val skin=KeyboardSkin(prefs)
    private val d=resources.displayMetrics.density
    private var code=""
    private var raw=false
    private var small=false
    private val preview=TextView(context).apply {
        gravity=Gravity.CENTER
        setTextColor(skin.ink)
        textSize=18f
        setSingleLine()
    }
    private fun LinearLayout.cell(name:String,weight:Float=1f,tone:Int=0,click:()->Unit):TextView {
        val button=TextView(context).apply {
            text=name
            textSize=if(name.length==1) 20f else 14f
            gravity=Gravity.CENTER
            setTextColor(skin.colors[tone])
            background=skin.toolbar(tone,d,false)
            setOnClickListener {
                if(prefs.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                click()
                update()
            }
        }
        addView(button,LayoutParams(0,-1,weight).apply { setMargins(4,4,4,4) })
        return button
    }
    private val top=LinearLayout(context)
    private val mode=top.cell("HEX",1.2f,2) { raw=!raw }
    private val prefix:TextView
    private val clear:TextView
    private val letters=mutableListOf<TextView>()
    private val submit:TextView
    private fun update() {
        clear.text=if(!raw) "清空" else if(small) "ABC" else "abc"
        for(key in letters) key.text=if(raw && small) key.text.toString().lowercase() else key.text.toString().uppercase()
        prefix.text=if(raw) "0x" else "U+文本"
        mode.text=if(raw) "U+" else "HEX"
        val value=unicodeScalar(code)
        preview.text=when {
            raw -> "HEX · 直接输入"
            code.isEmpty() -> "U+  输入码位"
            value==null -> "U+$code  无效码位"
            else -> "U+"+code.padStart(4,'0')+"    "+value
        }
        submit.text=if(raw) "空格" else "插入"
        submit.isEnabled=raw || value!=null
        submit.alpha=if(submit.isEnabled) 1f else .38f
    }
    init {
        background=skin.backdrop()
        orientation=VERTICAL
        top.addView(preview,LayoutParams(0,-1,4f))
        top.cell("ABC",1.2f,1,exit)
        addView(top,LayoutParams(-1,0,1f))
        val rows=listOf("789A","456B","123C","0FED").map { digits ->
            val row=LinearLayout(context)
            for(ch in digits) row.cell(ch.toString(),1f,if(ch.isDigit()) 8 else 2) {
                if(raw) insert(if(small) ch.lowercase() else ch.toString()) else if(code.length<6) code+=ch
            }.also { if(ch.isLetter()) letters.add(it) }
            addView(row,LayoutParams(-1,0,1f))
            row
        }
        rows[0].cell("⌫",1.25f,5) { if(raw) erase() else code=code.dropLast(1) }
        clear=rows[1].cell("清空",1.25f,3) { if(raw) small=!small else code="" }
        prefix=rows[2].cell("U+",1.25f,0) { insert(if(raw) "0x" else "U+"+code);code="" }
        submit=rows[3].cell("插入",1.25f,1) {
            if(raw) insert(" ") else unicodeScalar(code)?.let { insert(it);code="" }
        }
        update()
    }
}
