package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.*

// Keep visual child order, including overlaps and gaps, without building a list per MOVE.
internal fun LinearLayout.childAtX(x:Float):View? {
    for(i in 0 until childCount) {
        val child=getChildAt(i)
        if(x>=child.left && x<child.right) return child
    }
    return null
}

internal class CompositionView(context:Context, private val p:FuxiPrefs,
    private val interactive:Boolean=false, private val wheelPreview:Boolean=false, guideDemo:Boolean=false,private val simple:Boolean=false) : LinearLayout(context) {
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private val simpleTones=if(simple) IntArray(5,p::simpleColor) else IntArray(0)
    private fun tone(index:Int)=if(!simple)p.color(index) else when(index){
        0,1 -> simpleTones[0]
        3 -> simpleTones[1]
        4 -> simpleTones[4]
        else -> simpleTones[2]
    }
    private val invert=!simple && p.flag("inverse_keys",false) && android.os.Build.VERSION.SDK_INT>=29
    private fun pane(key:String,index:Int,radius:Int):GradientDrawable{
        val color=tone(index)
        return GradientDrawable().apply {
            cornerRadius=dp(radius).toFloat()
            if(simple || !p.flag(key,false))setColor(color) else {
                val a=p.number("glass",36).coerceIn(15,85)*255/100
                fun tint(c:Int)=androidx.core.graphics.ColorUtils.setAlphaComponent(c,a)
                orientation=GradientDrawable.Orientation.TOP_BOTTOM
                colors=intArrayOf(tint(androidx.core.graphics.ColorUtils.blendARGB(color,-1,.32f)),
                    tint(color),tint(androidx.core.graphics.ColorUtils.blendARGB(color,tone(4),.12f)))
                setStroke(maxOf(1,dp(1)),0x50ffffff)
            }
        }
    }
    private fun bg(index:Int)=GradientDrawable().apply {
        setColor(tone(index))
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
    private var lastResult:Choices?=null
    private var lastPrediction=false
    private var lastSelected=-1
    private var lastLabels=emptyList<String>()
    var touching=false
        private set
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        touching=event.actionMasked!=MotionEvent.ACTION_UP && event.actionMasked!=MotionEvent.ACTION_CANCEL
        val handled=super.dispatchTouchEvent(event)
        if(!handled && event.actionMasked==MotionEvent.ACTION_DOWN)touching=false
        return handled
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

    private fun label(value:String,size:Int,ink:Int,font:String="menu_font")=object:TextView(context){
        override fun onDraw(canvas:android.graphics.Canvas){
            if(!invert || android.os.Build.VERSION.SDK_INT<29){super.onDraw(canvas);return}
            val value=text.toString()
            val x=paddingLeft+(width-paddingLeft-paddingRight-paint.measureText(value))/2f
            canvas.drawKeyInk(value,x,baseline.toFloat(),paint,true)
        }
    }.apply {
        text=value
        textSize=size.toFloat()
        typeface=p.font(font)
        paint.isFakeBoldText=p.flag("key_bold",false)
        gravity=Gravity.CENTER
        setSingleLine()
        includeFontPadding=false
        setTextColor(if(invert) -1 else tone(ink))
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
    private val spellings=WordStrip(context)
    private val bubbleHeight=lineHeight(codeSize,"code_font")+dp(2)
    private fun surface(strip:WordStrip,h:Int):PopupWindow{
        strip.apply {
            val inset=dp(if(strip===spellings)2 else 5)
            background=if(strip===spellings)pane("glass_code",0,4) else pane("glass_sentence",0,10)
            setPadding(inset,0,inset,0)
            clipToOutline=true
        }
        return PopupWindow(strip,-2,h,false).apply {
            isClippingEnabled=false
            inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
            elevation=dp(3).toFloat()
            animationStyle=0
        }
    }
    private val sentence=if(interactive && !single)surface(upper,sentenceHeight) else null
    private val bubble=if(interactive && floating)surface(spellings,bubbleHeight) else null

    fun flightTarget():android.graphics.PointF? {
        if(!isShown || !hasSnapshot) return null
        val strip=when {
            floating && !exclusive && bubble?.isShowing==true -> spellings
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
        fun position(win:PopupWindow?,strip:WordStrip,h:Int,offset:Int):Int {
            if(win==null)return 0
            if(strip.line.childCount==0 || (exclusive && strip===spellings)){
                win.dismiss()
                return 0
            }
            strip.line.measure(MeasureSpec.UNSPECIFIED,MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY))
            val span=minOf(width,strip.line.measuredWidth+strip.paddingLeft+strip.paddingRight)
            val x=0
            val y=-height-offset-h-dp(2)
            if(win.isShowing)win.update(this,x,y,span,h)
            else {
                win.width=span
                try { win.showAsDropDown(this,x,y,Gravity.START) }
                catch(_:android.view.WindowManager.BadTokenException){win.dismiss()}
            }
            return h+dp(2)
        }
        val above=position(sentence,upper,sentenceHeight,0)
        position(bubble,spellings,bubbleHeight,above)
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
            val item=label(word.code+mark,codeSize,4,"code_font").apply {
                setTextColor(if(invert) -1 else if(index==at) tone(4) else tone(2))
                setPadding(dp(1),0,dp(1),0)
                paint.isUnderlineText=index<fixedCount
                spelling(index,edit)
            }
            line.addView(item,LayoutParams(-2,-1))
        }
        if(tail.isNotEmpty()) line.addView(label(tail,codeSize,4,"code_font").apply {
            setTextColor(if(invert) -1 else tone(4))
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
        if(!interactive && floating){
            spellings.background=pane("glass_code",0,4)
            spellings.setPadding(dp(2),0,dp(2),0)
            addView(spellings,LayoutParams(-2,bubbleHeight).apply {
                gravity=Gravity.START
                bottomMargin=dp(2)
            })
        }
        if(!single && !interactive) addView(LinearLayout(context).apply {
            background=pane("glass_sentence",0,10)
            addView(upper,LayoutParams(0,-1,1f))
            addView(close,LayoutParams(dp(38),-1))
        },LayoutParams(-1,sentenceHeight))
        addView(LinearLayout(context).apply {
            background=pane("glass_menu",1,p.number("radius",9))
            addView(lower,LayoutParams(0,-1,1f))
            if(single || interactive) addView(close,LayoutParams(dp(32),-1))
        },LayoutParams(-1,menuHeight))
    }
    private fun View.tap(action:()->Unit) {
        setOnClickListener {
            if(interactive && p.flag("haptics")) keyFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
                        if(p.flag("haptics")) v.keyFeedback(HapticFeedbackConstants.CLOCK_TICK)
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

    private val glidePosition=IntArray(2)
    private fun View.candidate(word:Segment,pick:(Segment)->Unit,glide:Boolean,enableWheel:Boolean) {
        tap { pick(word) }
        if(!interactive && !wheelPreview) return
        var choosing=false
        var over:View?=null
        fun hover(v:View?) {
            if(v===over) return
            over?.apply { scaleX=1f; scaleY=1f; translationY=0f }
            over=v
            v?.apply {
                scaleX=1.07f; scaleY=1.07f; translationY=-dp(2).toFloat()
                if(p.flag("haptics")) keyFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }
        var x=0f
        var y=0f
        if(enableWheel) setOnLongClickListener { v ->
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
                        val pos=glidePosition
                        lower.line.getLocationOnScreen(pos)
                        val finger=e.rawX-pos[0]
                        hover(if(e.rawY<pos[1] || e.rawY>pos[1]+height+dp(100)) null else
                            lower.line.childAtX(finger))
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
        lastResult=null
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
               boundaries:Set<Int> = emptySet(),onlyReverse:Boolean=false,prediction:Boolean=false) {
        if(onlyReverse!=exclusive || prediction!=lastPrediction) {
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
        if(prediction) {
            spellings.line.removeAllViews()
            upper.line.removeAllViews()
            val line=if(floating || single) spellings.line else upper.line
            line.addView(label("预测",codeSize,4,"code_font"),LayoutParams(-2,-1))
            requestLayout()
        } else if(changed && !exclusive) showSpelling(parts,tail,at,fixed.size,boundaries,edit)
        if(changed && !single && !prediction) {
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
                    setPadding(pad+dp(1),topInset,pad+dp(1),bottomInset)
                    if(!exclusive && codes && word.scheme!="raw") addView(label(word.code,codeSize,4,"code_font"))
                    val boundary=parts.take(i+1).sumOf { it.code.length } in boundaries
                    addView(label(word.text+if(boundary) "│" else "",textSize,if(i==at)4 else tint,"text_font").apply {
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
        if(!prediction && interactive && nativeFrame==null) close.setOnLongClickListener { onEditCode(parts.size); true }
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
        val menuChanged=resetMenu || candidatePresentationChanged(lastResult,result,lastPrediction,prediction) || visible!=previousWords || tip!=previousTip ||
            labels!=lastLabels || page!=previousPage
        if(!menuChanged && result===lastResult && !prediction && wheel==null &&
            canMoveHighlight(lastSelected,selected,visible.size,reverseEnabled)){
            // Keep text, listeners and scroll position when only the highlight moved.
            val cells=lower.line
            cells.getChildAt(lastSelected)?.background=null
            cells.getChildAt(selected)?.background=pane("glass_menu",3,p.number("radius",9))
        } else if(menuChanged || selected!=lastSelected) {
            val cells=lower.line
            wheel?.close()
            wheel=null
            cells.removeAllViews()
            reverseLabel=null
            // Resolve scoped theme preferences once per strip, not once per word.
            val gestures=visible.isNotEmpty() && !prediction && (interactive || wheelPreview)
            val glide=gestures && interactive && p.flag("glide_pick",false)
            val enableWheel=gestures && !simple && ThemeParts.wheel(context) && (wheelPreview || p.flag("candidate_wheel"))
            val reverseBelow=visible.isNotEmpty() && reverseEnabled && (exclusive || !p.flag("reverse_upper",false))
            visible.forEachIndexed { i,word ->
                cells.addView(cell().apply {
                    minimumWidth=dp(36)
                    if(i==selected) background=pane("glass_menu",3,p.number("radius",9))
                    val mark=if(result?.alternatives?.contains(word)==true) "≈ " else when(word.scheme) { "cloud" -> "☁ "; "path" -> "↶ "; else -> "" }
                    val reverse=reverseBelow && i==selected
                    if(!prediction && (hints && !exclusive || reverse)) {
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
                    if(prediction) tap { pick(word) } else candidate(word,pick,glide,enableWheel)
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
        lastPrediction=prediction
        lastResult=result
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
    private val swipe=CandidateSwipe()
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
        swipe.cancel()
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
                swipe.begin()
                touching=true; anchor=-1
                startX=scrollX
                x0=event.x; y0=event.y
            }
            MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_POINTER_UP -> swipe.cancel()
            MotionEvent.ACTION_CANCEL -> { touching=false; swipe.cancel() }
            MotionEvent.ACTION_UP -> touching=false
        }
        val result=super.dispatchTouchEvent(event)
        if(!result && event.actionMasked==MotionEvent.ACTION_DOWN){ touching=false; swipe.cancel() }
        if(event.actionMasked==MotionEvent.ACTION_UP && flip!=null) {
            val dx=event.x-x0
            val edge=if(dx<0) startX+width>=line.width-1 else startX<=1
            if(swipe.finish(dx,event.y-y0,event.eventTime-event.downTime,resources.displayMetrics.density) && edge)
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
