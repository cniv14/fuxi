package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

/** Two independently scrollable rows. No pending input is ever a placeholder menu item. */
internal class CompositionView(context:Context, private val p:FuxiPrefs) : LinearLayout(context) {
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun bg(index:Int) = GradientDrawable().apply {
        setColor(p.color(index))
        cornerRadius = dp(p.number("radius",10)).toFloat()
    }
    private fun label(value:String,size:Int,ink:Int,font:String="menu_font",click:(()->Unit)?=null) =
        TextView(context).apply {
            text=value
            textSize=size.toFloat()
            typeface=p.font(font)
            gravity=Gravity.CENTER
            setSingleLine()
            setTextColor(p.color(ink))
            val padding=dp(p.number("gap",6)/2+4)
            setPadding(padding,0,padding,0)
            if(click!=null) setOnClickListener { click() }
        }
    private val codeSize=p.number("code_size",15)
    private val textSize=p.number("text_size",21)
    private val menuSize=p.number("menu_size",20)
    private fun row(height:Int, color:Int) = LinearLayout(context).also {
        it.gravity=Gravity.CENTER_VERTICAL
        it.background=bg(color)
        val scaled=(height*resources.configuration.fontScale).toInt()
        addView(it,LayoutParams(-1,dp(maxOf(38,scaled+12))))
    }
    private fun scroller(parent:LinearLayout,weight:Float,end:Boolean=false):LinearLayout {
        val line=LinearLayout(context)
        val scroll=HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled=false
            addView(line,LayoutParams(-2,-1))
            if(end) post { fullScroll(View.FOCUS_RIGHT) }
        }
        parent.addView(scroll,LayoutParams(0,-1,weight))
        return line
    }
    init { orientation=VERTICAL }
    fun render(fixed:List<Segment>,pending:String,result:Choices?,page:Int=0,
               pick:(Segment)->Unit={},edit:(Int)->Unit={},turn:(Int)->Unit={},cancel:()->Unit={}) {
        removeAllViews()
        val top=row(maxOf(codeSize,textSize)*4/3,0)
        val hints=p.flag("show_tips",false)
        val menu=row(menuSize*4/3 + if(hints) 16 else 0,1)
        val max=p.number("menu_rows",7)
        val all=result?.words.orEmpty().filter { it.scheme!="raw" }
        val pageWords=all.drop(page*max).take(max)
        if(p.flag("show_code")) {
            val codes=scroller(top,1f,true)
            val raw=fixed.joinToString("") { it.code }+pending
            codes.addView(label(raw+"│",codeSize,4,"code_font"),LayoutParams(-2,-1))
        }
        val line=scroller(top,1.35f,true)
        fun tint(s:Segment)=if(!p.flag("color_text")) 2 else when(s.scheme) {
            "wubi86"->5
            "english"->7
            "raw"->8
            else->6
        }
        val preview=fixed+result?.sentence.orEmpty()
        preview.forEachIndexed { i,s ->
            if (s.scheme!="raw" || !p.flag("show_code")) line.addView(
                label(s.text,textSize,tint(s),"text_font") { edit(i) }.apply {
                    paint.isUnderlineText=i==fixed.size
                },LayoutParams(-2,-1))
        }
        top.addView(label("×",22,2,click=cancel).apply { contentDescription="取消编码" },LayoutParams(dp(40),-1))
        if(page>0) menu.addView(label("‹",22,4) { turn(page-1) },LayoutParams(dp(36),-1))
        val cells=scroller(menu,1f)
        pageWords.forEachIndexed { i,s ->
            val cell=LinearLayout(context).apply {
                gravity=Gravity.CENTER
                orientation=VERTICAL
                minimumWidth=dp(44)
                if(i==0 && page==0) background=bg(3)
                setOnClickListener { pick(s) }
            }
            if(hints) cell.addView(label(s.code,11,4,"code_font"))
            cell.addView(label(s.text,menuSize,2))
            cells.addView(cell,LayoutParams(-2,-1))
        }
        if(pageWords.isEmpty() && result!=null) cells.addView(label("回车输入原码",13,8))
        if((page+1)*max<all.size) menu.addView(label("›",22,4) { turn(page+1) },LayoutParams(dp(36),-1))
    }
}
