package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.*

/** IME hosts the sentence in Android's floating candidate area, settings inline. */
internal class CompositionView(context:Context, private val p:FuxiPrefs,
    private val floating:Boolean=false) : LinearLayout(context) {
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun bg(index:Int)=GradientDrawable().apply {
        setColor(p.color(index))
        cornerRadius=dp(p.number("radius",9)).toFloat()
    }
    private val codeSize=p.number("code_size",11)
    private val textSize=p.number("text_size",18)
    private val menuSize=p.number("menu_size",18)
    private val pad=dp(p.number("gap",4)/2+3)
    private val hints=p.flag("show_tips",true)
    private val scale=resources.configuration.fontScale
    val menuHeight=dp(maxOf(44,((menuSize*1.25f+if(hints) 14 else 0)*scale+5).toInt()))
    val sentence=LinearLayout(context).apply {
        gravity=Gravity.CENTER_VERTICAL
        background=bg(0)
        minimumHeight=dp(40)
        setPadding(dp(3),dp(2),0,dp(2))
    }
    private val menu=LinearLayout(context).apply {
        gravity=Gravity.CENTER_VERTICAL
        background=bg(1)
    }
    init {
        orientation=VERTICAL
        if(!floating) addView(sentence,LayoutParams(-1,-2))
        addView(menu,LayoutParams(-1,menuHeight))
    }
    private fun label(value:String,size:Int,ink:Int,font:String="menu_font")=TextView(context).apply {
        text=value
        textSize=size.toFloat()
        typeface=p.font(font)
        gravity=Gravity.CENTER
        setSingleLine()
        includeFontPadding=false
        setTextColor(p.color(ink))
    }
    private fun View.tap(action:()->Unit) {
        setOnClickListener {
            if(floating && p.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            action()
        }
    }
    private fun scroller(parent:LinearLayout,end:Boolean=false):LinearLayout {
        val line=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
        val scroll=HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled=false
            addView(line,FrameLayout.LayoutParams(-2,if(end) -2 else -1))
            if(end) post { fullScroll(View.FOCUS_RIGHT) }
        }
        parent.addView(scroll,LayoutParams(0,if(end) -2 else -1,1f))
        return line
    }
    private fun cell()=LinearLayout(context).apply {
        orientation=VERTICAL
        gravity=Gravity.CENTER
        setPadding(pad,0,pad,0)
    }
    fun render(fixed:List<Segment>,pending:String,result:Choices?,page:Int=0,focus:Int=-1,
               pick:(Segment)->Unit={},edit:(Int)->Unit={},turn:(Int)->Unit={},cancel:()->Unit={}) {
        sentence.removeAllViews()
        menu.removeAllViews()
        val line=scroller(sentence,true)
        val converted=result?.sentence.orEmpty()
        val parts=fixed+converted
        parts.forEachIndexed { i,word ->
            val active=i==(if(focus>=0) focus else parts.lastIndex)
            val tint=if(!p.flag("color_text")) 2 else when(word.scheme) {
                "wubi86" -> 5
                "english" -> 7
                "raw" -> 8
                else -> 6
            }
            val block=cell().apply {
                if(active) background=bg(3)
                if(p.flag("show_code") && word.scheme!="raw")
                    addView(label(word.code,codeSize,4,"code_font"))
                addView(label(word.text,textSize,tint,"text_font"))
                tap { edit(i) }
            }
            line.addView(block,LayoutParams(-2,-2))
        }
        if(focus>=0 && focus<parts.lastIndex) {
            val target=line.getChildAt(focus)
            line.post { target?.let { (line.parent as? HorizontalScrollView)?.scrollTo(it.left,0) } }
        }
        val tail=pending.drop(converted.sumOf { it.code.length })
        if(tail.isNotEmpty()) line.addView(label(tail+"│",codeSize.coerceAtLeast(14),4,"code_font"))
        sentence.addView(label("×",22,2).apply {
            contentDescription="取消输入"
            tap(cancel)
        },LayoutParams(dp(40),dp(40)))
        val max=p.number("menu_rows",7)
        val words=result?.words.orEmpty().filter { it.scheme!="raw" }
        fun arrow(next:Int) {
            menu.addView(label(if(next>page) "›" else "‹",21,4).apply {
                contentDescription=if(next>page) "下一页" else "上一页"
                tap { turn(next) }
            },LayoutParams(dp(32),-1))
        }
        if(page>0) arrow(page-1)
        val cells=scroller(menu)
        words.drop(page*max).take(max).forEachIndexed { i,word ->
            cells.addView(cell().apply {
                minimumWidth=dp(38)
                if(i==0 && page==0) background=bg(3)
                if(hints) addView(label(word.code,10,4,"code_font"))
                addView(label(word.text,menuSize,2))
                tap { pick(word) }
            },LayoutParams(-2,-1))
        }
        if(words.isEmpty() && result!=null && pending.isNotEmpty())
            cells.addView(label("  回车输入原码",13,8))
        if(pending.isEmpty() && fixed.isNotEmpty() && words.isEmpty()) cells.addView(label("  空格提交整句",13,4))
        if((page+1)*max<words.size) arrow(page+1)
    }
}
