package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.*

/** Only the numeric grid is narrowed. Candidate and toolbar geometry stay unchanged. */
internal class NumberPanel(context:Context,val digit:Int,private val prefs:FuxiPrefs,
                           private val insert:(String)->Unit,private val close:()->Unit):LinearLayout(context) {
    private val forms=numberForms(digit)
    private var open="上下标"
    private val list=LinearLayout(context).apply { orientation=VERTICAL }
    private val scroll=ScrollView(context)
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun tile(color:Int)=GradientDrawable().apply { setColor(color); cornerRadius=dp(9).toFloat() }
    private fun control(s:String,size:Int,selected:Boolean=false,click:()->Unit)=TextView(context).apply {
        gravity=Gravity.CENTER
        text=s
        textSize=size.toFloat()
        setTextColor(prefs.color(if(selected) 4 else 2))
        background=tile(prefs.color(if(selected) 3 else 1))
        setSingleLine()
        includeFontPadding=false
        setOnClickListener {
            if(prefs.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            click()
        }
    }
    private fun render() {
        list.removeAllViews()
        for((title,values) in forms) {
            val selected=title==open
            list.addView(control(title+if(selected) "  ▴" else "  ▾",13,selected) {
                open=if(selected) "" else title
                render()
            },LayoutParams(-1,dp(34)).apply { topMargin=dp(3) })
            if(selected) {
                val header=list.getChildAt(list.childCount-1)
                for(line in values.chunked(3)) {
                    list.addView(LinearLayout(context).apply {
                        for(value in line) addView(control(value,19) { insert(value) }.apply {
                            contentDescription="$title $value"
                        },LayoutParams(0,-1,1f).apply { setMargins(dp(1),dp(1),dp(1),dp(1)) })
                    },LayoutParams(-1,dp(38)))
                }
                scroll.post { if(header.parent===list) scroll.scrollTo(0,header.top) }
            }
        }
    }
    init {
        orientation=VERTICAL
        background=tile(prefs.color(0))
        setPadding(dp(3),dp(3),dp(3),dp(3))
        addView(control("$digit  扩展  ×",14,true,close).apply { contentDescription="收起数字扩展" },LayoutParams(-1,dp(36)))
        scroll.addView(list)
        addView(scroll,LayoutParams(-1,0,1f))
        render()
    }
}
