package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.*

internal class CompositionView(context:Context, private val p:FuxiPrefs,
    private val interactive:Boolean=false, private val wheelPreview:Boolean=false, guideDemo:Boolean=false) : LinearLayout(context) {
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun bg(index:Int)=GradientDrawable().apply {
        setColor(p.color(index))
        cornerRadius=dp(p.number("radius",9)).toFloat()
    }
    var reshape:(Int,Boolean,Float)->Unit={ _,_,_ -> }
    var tune:(Segment,WordAction)->Unit={ _,_ -> }
    private var wheel:Orbit?=null
    var nativeFrame:LiveFrame?=null
    var canForget=false
    var onNativePage:(Boolean)->Unit={}
    var onEditCode:(Int)->Unit={}
    var onCaret:(Int)->Unit={}
    var rolling=-1
    private val reverseEnabled=interactive && p.flag("reverse_code",false)
    private var reverseLabel:TextView?=null
    private var exclusive=false
    fun reverse(text:String) {
        reverseLabel?.let {
            it.text=text
        }
    }
    private var lastSelected=-1
    private var lastLabels=emptyList<String>()
    var touching=false
        private set
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        touching=event.actionMasked!=MotionEvent.ACTION_UP && event.actionMasked!=MotionEvent.ACTION_CANCEL
        return super.dispatchTouchEvent(event)
    }
    private val codeSize=p.number("code_size",11)
    private val textSize=p.number("text_size",18)
    private val menuSize=p.number("menu_size",18)
    private val pad=dp(p.number("gap",4)/2+2)
    private val single=!guideDemo && p.flag("candidate_single",false)
    private val floating=!guideDemo && p.flag("show_code") && (single || p.flag("floating_code"))
    private val hints=!single && p.flag("show_tips",true)
    private val codes=guideDemo || !floating && p.flag("show_code")
    private var previousFixed=-1
    private var previousCuts=emptySet<Int>()
    private val max=p.number("menu_rows",7)
    private val tintWords=p.flag("color_text")
    private val upper=WordStrip(context)
    private val lower=WordStrip(context)
    private val close=label("×",22,2).apply { contentDescription="取消输入" }
    private var previousParts=emptyList<Segment>()
    private var previousTail=""
    private var previousFocus=-1
    private var previousPage=-1
    private var previousTarget:Segment?=null
    private var previousWords=emptyList<Segment>()
    private var previousTip=""
    private var previousPending=""
    val browsing get()=lower.scrollX>0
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
    private val menuHeight=maxOf(dp(if(single) 40 else 36),lineHeight(menuSize,"menu_font")+
        (if(hints || reverseEnabled) lineHeight(10,"code_font") else 0)+extra)
    val reservedHeight=menuHeight+if(single || interactive) 0 else sentenceHeight
    private val sentence=if(interactive && !single) PopupWindow(upper,-2,sentenceHeight,false).apply {
        upper.background=GradientDrawable().apply {
            setColor(p.color(0))
            cornerRadius=dp(12).toFloat()
        }
        upper.clipToOutline=true
        upper.setPadding(dp(5),0,dp(5),0)
        isClippingEnabled=false
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
        elevation=dp(5).toFloat()
        animationStyle=0
    } else null

    private val spellings=WordStrip(context).apply {
        background=GradientDrawable().apply {
            setColor(p.color(0))
            setStroke(dp(1),p.color(3))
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

    fun flightTarget():android.graphics.PointF? {
        if(!isShown || !hasSnapshot) return null
        val strip=when {
            floating && bubble?.isShowing==true -> spellings
            codes || previousTail.isNotEmpty() && !single -> upper
            else -> lower
        }
        val index=when {
            strip===lower -> 0
            previousTail.isNotEmpty() -> strip.line.childCount-1
            else -> previousFocus.coerceAtLeast(0)
        }
        val item=strip.line.getChildAt(index) ?: return null
        val code=if(item is LinearLayout) item.getChildAt(0) ?: item else item
        val pos=IntArray(2)
        if(!code.isLaidOut || !code.isAttachedToWindow || strip.width==0) return null
        strip.getLocationOnScreen(pos)
        val left=pos[0].toFloat()
        val right=left+strip.width
        code.getLocationOnScreen(pos)
        val end=(pos[0]+code.width-code.paddingRight-dp(4)).toFloat()
        return android.graphics.PointF(end.coerceIn(left,right),pos[1]+code.height*.54f)
    }

    fun hideBubble() {
        wheel?.close()
        wheel=null
        touching=false
        sentence?.dismiss()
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
        if(!isShown || !isAttachedToWindow || !hasSnapshot || width<=0) return
        var above=0
        sentence?.let { win ->
            if(upper.line.childCount==0)win.dismiss() else {
                upper.line.measure(MeasureSpec.UNSPECIFIED,MeasureSpec.makeMeasureSpec(sentenceHeight,MeasureSpec.EXACTLY))
                val span=minOf(width,upper.line.measuredWidth+dp(12))
                above=sentenceHeight+dp(4)
                val left=(width-span)/2
                if(win.isShowing)win.update(this,left,-height-above,span,sentenceHeight)
                else {
                    win.width=span
                    try { win.showAsDropDown(this,left,-height-above,Gravity.START) }
                    catch(_:android.view.WindowManager.BadTokenException){win.dismiss()}
                }
            }
        }
        val window=bubble ?: return
        if(exclusive){window.dismiss();return}
        spellings.line.measure(MeasureSpec.UNSPECIFIED,MeasureSpec.makeMeasureSpec(bubbleHeight,MeasureSpec.EXACTLY))
        val w=minOf(width,spellings.line.measuredWidth+dp(14))
        val x=(width-w)/2
        val y=-height-above-bubbleHeight-dp(4)
        if(window.isShowing) {
            window.update(this,x,y,w,bubbleHeight)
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
                setTextColor(if(index==at) p.color(4) else p.color(2))
                setPadding(dp(4),0,dp(4),0)
                paint.isUnderlineText=index<fixedCount
                spelling(index,edit)
            }
            line.addView(item,LayoutParams(-2,-1))
        }
        if(tail.isNotEmpty()) line.addView(label(tail,maxOf(16,codeSize),4,"code_font").apply {
            setTextColor(p.color(4))
        },LayoutParams(-2,-1))
        val end=at==parts.lastIndex
        spellings.reveal(if(end) line.childCount-1 else at,end)
        requestLayout()
    }

    init {
        orientation=VERTICAL
        lower.flip={ next ->
            val frame=nativeFrame
            if(frame!=null && (if(next) !frame.last else frame.page>0)) onNativePage(next)
        }
        if(!interactive && floating) addView(spellings,LayoutParams(-2,bubbleHeight).apply {
            gravity=Gravity.CENTER_HORIZONTAL
            bottomMargin=dp(5)
        })
        if(!single && !interactive) addView(LinearLayout(context).apply {
            background=bg(0)
            addView(upper,LayoutParams(0,-1,1f))
            addView(close,LayoutParams(dp(38),-1))
        },LayoutParams(-1,sentenceHeight))
        addView(LinearLayout(context).apply {
            background=bg(1)
            addView(lower,LayoutParams(0,-1,1f))
            if(single || interactive) addView(close,LayoutParams(dp(32),-1))
        },LayoutParams(-1,menuHeight))
    }
    private fun View.tap(action:()->Unit) {
        setOnClickListener {
            if(interactive && p.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            action()
        }
    }
    private fun View.spelling(index:Int,edit:(Int)->Unit) {
        if(interactive && nativeFrame!=null) {
            var x=0f
            setOnTouchListener { _,event ->
                if(event.actionMasked==MotionEvent.ACTION_DOWN) x=event.x
                false
            }
            tap {
                val n=nativeFrame?.input?.length ?: return@tap
                val fraction=((x-paddingLeft)/(width-paddingLeft-paddingRight).coerceAtLeast(1)).coerceIn(0f,1f)
                onCaret((fraction*n+.5f).toInt())
            }
            return
        }
        tap { edit(index) }
        if(interactive) setOnLongClickListener { onEditCode(index); true }
        if(!interactive || p.pure || !p.flag("code_swipe")) return
        var x=0f
        var y=0f
        var vertical=false
        setOnTouchListener { v,e ->
            val dy=e.y-y
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x=e.x; y=e.y; vertical=false }
                MotionEvent.ACTION_MOVE -> if(kotlin.math.abs(dy)>dp(12) && kotlin.math.abs(dy)>kotlin.math.abs(e.x-x)) {
                    vertical=true
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    v.isPressed=false
                }
                MotionEvent.ACTION_CANCEL -> vertical=false
                MotionEvent.ACTION_UP -> if(vertical) {
                    if(kotlin.math.abs(dy)>dp(16)) {
                        if(p.flag("haptics")) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        val ratio=(x-v.paddingLeft)/(v.width-v.paddingLeft-v.paddingRight).coerceAtLeast(1)
                        reshape(index,dy<0,ratio.coerceIn(0f,1f))
                    }
                    v.isPressed=false
                    return@setOnTouchListener true
                }
            }
            false
        }
    }

    private fun View.candidate(word:Segment,pick:(Segment)->Unit) {
        tap { pick(word) }
        if(!interactive && !wheelPreview) return
        val glide=interactive && p.flag("glide_pick",false)
        var choosing=false
        var over:View?=null
        fun hover(v:View?) {
            if(v===over) return
            over?.apply { scaleX=1f; scaleY=1f; translationY=0f }
            over=v
            v?.apply {
                scaleX=1.07f; scaleY=1.07f; translationY=-dp(2).toFloat()
                if(p.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }
        var x=0f
        var y=0f
        if(wheelPreview || p.flag("candidate_wheel")) setOnLongClickListener { v ->
            if(choosing) return@setOnLongClickListener false
            val native=nativeFrame!=null
            val actions=if(native) listOf(WordAction.Pick,WordAction.Pin)+
                (if(canForget) listOf(WordAction.Forget) else emptyList()) else p.wordWheel
            val menu=Orbit(v,actions.map { if(native && it==WordAction.Pin) "高亮" else it.title },p) { choice -> tune(word,actions[choice]) }
            if(!menu.open(x,y)) return@setOnLongClickListener false
            v.parent.requestDisallowInterceptTouchEvent(true)
            wheel=menu
            true
        }
        setOnTouchListener { _,e ->
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x=e.x; y=e.y; choosing=false }
                MotionEvent.ACTION_MOVE -> {
                    if(glide && !choosing && wheel==null && e.y-y>dp(16) && e.y-y>kotlin.math.abs(e.x-x)) {
                        choosing=true
                        cancelLongPress()
                        parent.requestDisallowInterceptTouchEvent(true)
                    }
                    if(choosing) {
                        val pos=IntArray(2)
                        lower.line.getLocationOnScreen(pos)
                        val finger=e.rawX-pos[0]
                        hover(if(e.rawY<pos[1] || e.rawY>pos[1]+height+dp(100)) null else
                            (0 until lower.line.childCount).map { lower.line.getChildAt(it) }
                                .firstOrNull { finger>=it.left && finger<it.right })
                    } else wheel?.move(e)
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> {
                    if(choosing) {
                        val selected=over
                        hover(null)
                        choosing=false
                        isPressed=false
                        if(e.actionMasked==MotionEvent.ACTION_UP) selected?.performClick()
                        return@setOnTouchListener true
                    }
                    val menu=wheel
                    wheel=null
                    menu?.move(e)
                    menu?.close(e.actionMasked==MotionEvent.ACTION_UP)
                }
            }
            false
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
        lastSelected=-1
        previousPage=-1
        previousTail=""
        previousTarget=null
        previousWords=emptyList()
        previousTip=""
        upper.reset()
        lower.reset()
    }

    fun render(fixed:List<Segment>,pending:String,result:Choices?,page:Int=0,focus:Int=-1,
               pick:(Segment)->Unit={},edit:(Int)->Unit={},cancel:()->Unit={},
               boundaries:Set<Int> = emptySet(),onlyReverse:Boolean=false) {
        if(onlyReverse!=exclusive) {
            resetPosition()
            exclusive=onlyReverse
        }
        val converted=result?.sentence.orEmpty()
        val parts=fixed+converted
        val tail=if(converted.singleOrNull()?.scheme=="rime") "" else pending.drop(converted.sumOf { it.code.length })
        val at=if(focus>=0) focus else parts.lastIndex
        val target=parts.getOrNull(at)
        val markersChanged=fixed.size!=previousFixed || boundaries!=previousCuts
        val changed=parts!=previousParts || tail!=previousTail || at!=previousFocus || markersChanged
        if(changed && !exclusive) showSpelling(parts,tail,at,fixed.size,boundaries,edit)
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
                    if(!exclusive && codes && word.scheme!="raw") addView(label(word.code,codeSize,4,"code_font"))
                    val boundary=parts.take(i+1).sumOf { it.code.length } in boundaries
                    addView(label(word.text+if(boundary) "│" else "",textSize,tint,"text_font").apply {
                        paint.isUnderlineText=i<fixed.size
                    })
                    spelling(i,edit)
                }
                line.addView(block,LayoutParams(-2,-1))
            }
            if(!exclusive && tail.isNotEmpty()) line.addView(label(tail+"│",codeSize.coerceAtLeast(14),4,"code_font"),
                LayoutParams(-2,-1))
            val follow=at==parts.lastIndex
            requestLayout()
            upper.reveal(if(follow) line.childCount-1 else at,follow)
        }
        close.tap(cancel)
        if(interactive && nativeFrame==null) close.setOnLongClickListener { onEditCode(parts.size); true }
        else close.setOnLongClickListener(null)
        val words=candidateWords(single,fixed,result)
        val visible=words
        val tip=when {
            words.isNotEmpty() -> ""
            result!=null && pending.isNotEmpty() -> "  回车输入原码"
            pending.isEmpty() && fixed.isNotEmpty() -> "  空格提交整句"
            else -> ""
        }
        val frame=nativeFrame
        val selected=rolling.takeIf { it in words.indices } ?: frame?.selected ?: 0
        val labels=frame?.labels.orEmpty()
        val resetMenu=at!=previousFocus || target!=previousTarget || pending!=previousPending
        if(resetMenu || visible!=previousWords || tip!=previousTip || selected!=lastSelected ||
            labels!=lastLabels || page!=previousPage) {
            val cells=lower.line
            wheel?.close()
            wheel=null
            cells.removeAllViews()
            reverseLabel=null
            visible.forEachIndexed { i,word ->
                cells.addView(cell().apply {
                    minimumWidth=dp(36)
                    if(i==selected) background=bg(3)
                    val mark=if(result?.alternatives?.contains(word)==true) "≈ " else when(word.scheme) { "cloud" -> "☁ "; "path" -> "↶ "; else -> "" }
                    val reverse=reverseEnabled && (!p.flag("reverse_upper",false) || exclusive) && i==selected
                    if(hints && !exclusive || reverse) {
                        val hint=if(!hints || reverse) "" else if(frame!=null) listOfNotNull(labels.getOrNull(i),word.code.takeIf { it.isNotBlank() }).joinToString("  ")
                            else mark+word.code
                        val code=label(hint,10,4,"code_font")
                        if(reverse) {
                            reverseLabel=code
                        }
                        addView(code)
                    }
                    val title=if(word.scheme=="path") {
                        val path=result?.paths?.firstOrNull { it.pathWord()==word }.orEmpty()
                        (if(path.size>3) "…" else "")+path.takeLast(3).joinToString("·") { it.text }
                    } else word.text
                    addView(label((if(hints) "" else mark)+title,menuSize,if(word.scheme=="cloud") 4 else 2))
                    candidate(word,pick)
                },LayoutParams(-2,-1))
            }
            if(frame!=null && (frame.page>0 || !frame.last)) {
                cells.addView(label("  ${frame.page+1}  "+if(frame.last) "末页  " else "›  ",12,4).apply {
                    contentDescription="第 ${frame.page+1} 页，左右滑动翻页"
                    tap { onNativePage(!frame.last) }
                },LayoutParams(-2,-1))
            }
            if(tip.isNotEmpty()) cells.addView(label(tip,13,8),LayoutParams(-2,-1))
        }
        if(rolling>=0 && selected!=lastSelected) lower.reveal(selected,false,selected==0)
        else if(frame!=null && (resetMenu || page!=previousPage || selected!=lastSelected))
            lower.reveal(selected,false,selected==0)
        else if(resetMenu || page!=previousPage) lower.reveal(page*max,false,true)
        lastSelected=selected
        lastLabels=labels
        previousPending=pending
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
    private var alignStart=false
    private var touching=false
    private var allowFling=false
    var flip:((Boolean)->Unit)?=null
    private var x0=0f
    private var y0=0f
    private var startX=0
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
    fun reveal(index:Int,tail:Boolean,start:Boolean=false) {
        if(touching) return
        allowFling=false
        anchor=index
        followTail=tail
        alignStart=start
        requestLayout()
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching=true; anchor=-1
                startX=scrollX
                x0=event.x; y0=event.y
            }
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> touching=false
        }
        val result=super.dispatchTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP && flip!=null) {
            val dx=event.x-x0
            val edge=if(dx<0) startX+width>=line.width-1 else startX<=1
            if(edge && kotlin.math.abs(dx)>36*resources.displayMetrics.density &&
                kotlin.math.abs(dx)>kotlin.math.abs(event.y-y0)*1.6f && event.eventTime-event.downTime<400)
                flip?.invoke(dx<0)
        }
        return result
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        super.onLayout(changed,l,t,r,b)
        val index=anchor
        anchor=-1
        if(index<0 || touching || width==0) return
        val cell=line.getChildAt(index) ?: return
        val x=if(alignStart) cell.left else revealWord(scrollX,width-paddingLeft-paddingRight,line.width,cell.left,cell.right,followTail)
        if(x!=scrollX) scrollTo(x,0)
    }
}
