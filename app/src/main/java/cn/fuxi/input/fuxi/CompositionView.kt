package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.*

internal class CompositionView(context:Context, private val p:FuxiPrefs,
    private val interactive:Boolean=false) : LinearLayout(context) {
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun bg(index:Int)=GradientDrawable().apply {
        setColor(p.color(index))
        cornerRadius=dp(p.number("radius",9)).toFloat()
    }
    private val codeSize=p.number("code_size",11)
    private val textSize=p.number("text_size",18)
    private val menuSize=p.number("menu_size",18)
    private val pad=dp(p.number("gap",4)/2+2)
    private val single=p.flag("candidate_single",false)
    private val floating=p.flag("show_code") && (single || p.flag("floating_code"))
    private val hints=!single && p.flag("show_tips",true)
    private val codes=!floating && p.flag("show_code")
    private var previousFixed=-1
    private var previousCuts=emptySet<Int>()
    private val max=p.number("menu_rows",7)
    private val tintWords=p.flag("color_text")
    private val upper=WordStrip(context)
    private val lower=WordStrip(context)
    private val close=label("×",22,2).apply { contentDescription="取消输入" }
    private val back=label("‹",21,4).apply { contentDescription="上一页" }
    private val next=label("›",21,4).apply { contentDescription="下一页" }
    private var previousParts=emptyList<Segment>()
    private var previousTail=""
    private var previousFocus=-1
    private var previousPage=-1
    private var previousTarget:Segment?=null
    private var previousWords=emptyList<Segment>()
    private var previousTip=""
    val hasSnapshot get()=previousPage>=0

    private fun label(value:String,size:Int,ink:Int,font:String="menu_font")=TextView(context).apply {
        text=value
        textSize=size.toFloat()
        typeface=p.font(font)
        gravity=Gravity.CENTER
        setSingleLine()
        includeFontPadding=false
        setTextColor(p.color(ink))
    }
    // Reserve the chosen height across raw, converted and idle states.
    private fun lineHeight(size:Int,font:String):Int {
        val sample=label("国Ag",size,2,font)
        sample.measure(MeasureSpec.UNSPECIFIED,MeasureSpec.UNSPECIFIED)
        return sample.measuredHeight
    }
    private val topInset=dp(p.number("candidate_top",p.number("candidate_inset",2)))
    private val bottomInset=dp(p.number("candidate_bottom",p.number("candidate_inset",2)))
    private val extra=topInset+bottomInset
    private val sentenceHeight=maxOf(dp(32),lineHeight(textSize,"text_font")+
        (if(codes) lineHeight(codeSize,"code_font") else 0)+extra,
        lineHeight(codeSize.coerceAtLeast(14),"code_font")+extra)
    private val menuHeight=maxOf(dp(if(single) 48 else 32),lineHeight(menuSize,"menu_font")+
        (if(hints) lineHeight(10,"code_font") else 0)+extra)
    val reservedHeight=menuHeight+if(single) 0 else sentenceHeight

    private val spellings=WordStrip(context).apply {
        background=GradientDrawable().apply {
            setColor(0xfaf8faff.toInt())
            cornerRadius=dp(12).toFloat()
        }
        setPadding(dp(6),0,dp(6),0)
        clipToOutline=true
    }
    private val bubbleHeight=maxOf(dp(34),lineHeight(maxOf(16,codeSize),"code_font")+dp(8))
    private val bubble=if(interactive && floating) PopupWindow(spellings,-2,bubbleHeight,false).apply {
        isClippingEnabled=false
        isTouchable=true
        elevation=dp(5).toFloat()
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
        animationStyle=0
    } else null

    fun hideBubble() {
        bubble?.dismiss()
    }

    override fun onDetachedFromWindow() {
        hideBubble()
        super.onDetachedFromWindow()
    }

    // Anchor to the input view. The popup never changes the height reported
    // to the application, even for a composition wider than the screen.
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        super.onLayout(changed,l,t,r,b)
        val window=bubble ?: return
        if(!isShown || !isAttachedToWindow || !hasSnapshot || width<=0) return
        spellings.line.measure(MeasureSpec.UNSPECIFIED,MeasureSpec.makeMeasureSpec(bubbleHeight,MeasureSpec.EXACTLY))
        val w=minOf(width,spellings.line.measuredWidth+dp(14))
        val x=(width-w)/2
        val y=-height-bubbleHeight-dp(4)
        if(window.isShowing) {
            if(window.width!=w || changed) window.update(this,x,y,w,bubbleHeight)
        } else {
            window.width=w
            try { window.showAsDropDown(this,x,y,Gravity.START) }
            catch(_:android.view.WindowManager.BadTokenException) { window.dismiss() }
        }
    }

    private fun showSpelling(parts:List<Segment>,tail:String,at:Int,fixedCount:Int,
                             boundaries:Set<Int>,edit:(Int)->Unit) {
        if(!floating) return
        val line=spellings.line
        line.removeAllViews()
        var offset=0
        parts.forEachIndexed { index,word ->
            offset+=word.code.length
            val mark=if(offset in boundaries) "│" else ""
            val item=label(word.code+mark,maxOf(16,codeSize),4,"code_font").apply {
                setTextColor(if(index==at) 0xff155be0.toInt() else 0xff4086ff.toInt())
                setPadding(dp(4),0,dp(4),0)
                paint.isUnderlineText=index<fixedCount
                tap { edit(index) }
            }
            line.addView(item,LayoutParams(-2,-1))
        }
        if(tail.isNotEmpty()) line.addView(label(tail,maxOf(16,codeSize),4,"code_font").apply {
            setTextColor(0xff4086ff.toInt())
        },LayoutParams(-2,-1))
        val end=at==parts.lastIndex
        spellings.reveal(if(end) line.childCount-1 else at,end)
        requestLayout()
    }

    init {
        orientation=VERTICAL
        if(!interactive && floating) addView(spellings,LayoutParams(-2,bubbleHeight).apply {
            gravity=Gravity.CENTER_HORIZONTAL
            bottomMargin=dp(5)
        })
        if(!single) addView(LinearLayout(context).apply {
            background=bg(0)
            addView(upper,LayoutParams(0,-1,1f))
            addView(close,LayoutParams(dp(38),-1))
        },LayoutParams(-1,sentenceHeight))
        addView(LinearLayout(context).apply {
            background=bg(1)
            addView(back,LayoutParams(dp(32),-1))
            addView(lower,LayoutParams(0,-1,1f))
            addView(next,LayoutParams(dp(32),-1))
            if(single) addView(close,LayoutParams(dp(32),-1))
        },LayoutParams(-1,menuHeight))
    }
    private fun View.tap(action:()->Unit) {
        setOnClickListener {
            if(interactive && p.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            action()
        }
    }
    private fun cell()=LinearLayout(context).apply {
        orientation=VERTICAL
        gravity=Gravity.CENTER
        setPadding(pad,topInset,pad,bottomInset)
    }

    fun resetPosition() {
        if(!hasSnapshot) return
        hideBubble()
        spellings.reset()
        previousFixed=-1
        previousCuts=emptySet()
        previousParts=emptyList()
        previousFocus=-1
        previousPage=-1
        previousTail=""
        previousTarget=null
        previousWords=emptyList()
        previousTip=""
        upper.reset()
        lower.reset()
    }

    fun render(fixed:List<Segment>,pending:String,result:Choices?,page:Int=0,focus:Int=-1,
               pick:(Segment)->Unit={},edit:(Int)->Unit={},turn:(Int)->Unit={},cancel:()->Unit={},
               boundaries:Set<Int> = emptySet()) {
        val converted=result?.sentence.orEmpty()
        val parts=fixed+converted
        val tail=pending.drop(converted.sumOf { it.code.length })
        val at=if(focus>=0) focus else parts.lastIndex
        val target=parts.getOrNull(at)
        val markersChanged=fixed.size!=previousFixed || boundaries!=previousCuts
        val changed=parts!=previousParts || tail!=previousTail || at!=previousFocus || markersChanged
        if(changed) showSpelling(parts,tail,at,fixed.size,boundaries,edit)
        if(changed && !single) {
            val common=if(markersChanged) 0 else parts.indices.firstOrNull { i ->
                previousParts.getOrNull(i)!=parts[i] || (i==at)!=(i==previousFocus)
            } ?: parts.size
            val line=upper.line
            if(line.childCount>common) line.removeViews(common,line.childCount-common)
            for(i in common until parts.size) {
                val word=parts[i]
                val tint=if(!tintWords) 2 else when(word.scheme) {
                    "wubi86" -> 5
                    "english" -> 7
                    "raw" -> 8
                    else -> 6
                }
                val block=cell().apply {
                    if(i==at) background=bg(3)
                    if(codes && word.scheme!="raw") addView(label(word.code,codeSize,4,"code_font"))
                    val boundary=parts.take(i+1).sumOf { it.code.length } in boundaries
                    addView(label(word.text+if(boundary) "│" else "",textSize,tint,"text_font").apply {
                        paint.isUnderlineText=i<fixed.size
                    })
                    tap { edit(i) }
                }
                line.addView(block,LayoutParams(-2,-1))
            }
            if(tail.isNotEmpty()) line.addView(label(tail+"│",codeSize.coerceAtLeast(14),4,"code_font"),
                LayoutParams(-2,-1))
            val follow=at==parts.lastIndex
            upper.reveal(if(follow) line.childCount-1 else at,follow)
        }
        close.tap(cancel)
        val words=candidateWords(single,fixed,result)
        val visible=words.drop(page*max).take(max)
        val tip=when {
            words.isNotEmpty() -> ""
            result!=null && pending.isNotEmpty() -> "  回车输入原码"
            pending.isEmpty() && fixed.isNotEmpty() -> "  空格提交整句"
            else -> ""
        }
        back.visibility=if(page>0) VISIBLE else GONE
        next.visibility=if((page+1)*max<words.size) VISIBLE else GONE
        back.tap { turn(page-1) }
        next.tap { turn(page+1) }
        val resetMenu=page!=previousPage || at!=previousFocus || target!=previousTarget
        if(resetMenu || visible!=previousWords || tip!=previousTip) {
            val cells=lower.line
            cells.removeAllViews()
            visible.forEachIndexed { i,word ->
                cells.addView(cell().apply {
                    minimumWidth=dp(36)
                    if(i==0 && page==0) background=bg(3)
                    if(hints) addView(label(word.code,10,4,"code_font"))
                    addView(label(word.text,menuSize,2))
                    tap { pick(word) }
                },LayoutParams(-2,-1))
            }
            if(tip.isNotEmpty()) cells.addView(label(tip,13,8),LayoutParams(-2,-1))
            if(resetMenu) lower.reveal(0,false)
        }
        previousFixed=fixed.size
        previousCuts=boundaries.toSet()
        previousParts=parts
        previousTail=tail
        previousFocus=at
        previousTarget=target
        previousPage=page
        previousWords=visible
        previousTip=tip
    }
}

/** Resolve one anchor after measurement, before drawing. Never post a second scroll. */
private class WordStrip(context:Context):HorizontalScrollView(context) {
    val line=LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
    private var anchor=-1
    private var followTail=false
    private var touching=false
    private var allowFling=false
    override fun fling(velocityX:Int) {
        allowFling=true
        super.fling(velocityX)
    }
    override fun computeScroll() {
        // A previous fling must not move a newly anchored sentence or page.
        if(allowFling) super.computeScroll()
    }
    init {
        isHorizontalScrollBarEnabled=false
        isSmoothScrollingEnabled=false
        overScrollMode=OVER_SCROLL_NEVER
        addView(line,FrameLayout.LayoutParams(-2,-1))
    }
    fun reset() {
        touching=false
        allowFling=false
        anchor=-1
        line.removeAllViews()
        scrollTo(0,0)
    }
    fun reveal(index:Int,tail:Boolean) {
        if(touching) return
        allowFling=false
        anchor=index
        followTail=tail
        requestLayout()
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { touching=true; anchor=-1 }
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> touching=false
        }
        return super.dispatchTouchEvent(event)
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        super.onLayout(changed,l,t,r,b)
        val index=anchor
        anchor=-1
        if(index<0 || touching || width==0) return
        val cell=line.getChildAt(index) ?: return
        val x=revealWord(scrollX,width-paddingLeft-paddingRight,line.width,cell.left,cell.right,followTail)
        if(x!=scrollX) scrollTo(x,0)
    }
}
