package cn.fuxi.input.fuxi

import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import cn.fuxi.R
import android.view.HapticFeedbackConstants

internal class FuxiKeyView(private val board: FuxiKeyboard, private val key: Key,private val usage:KeyUsage,numeric:Boolean) : View(board.context) {
    private val d = resources.displayMetrics.density
    private val tapOnly=board.simple && key.main!="Stick"
    private val touchSlop=if(tapOnly) ViewConfiguration.get(context).scaledTouchSlop else 0
    private val digit=if(numeric) key.main.singleOrNull()?.digitToIntOrNull() else null
    private var startX = 0f
    private var startY = 0f
    private var orbit:Orbit?=null
    private var held = false
    private var languageHold=false
    private var releaseVoice:((Boolean)->Unit)?=null
    private var matrix:ArrowMatrix?=null
    private var sliding=false
    private var steps=0
    private var deleteX=0f
    private val punctuation=!board.simple && (key.main=="，" || key.main=="。")
    private val shortcut=key.wheel.isEmpty() && (key.main=="，" && key.down in listOf("language",",") ||
        key.main=="。" && key.down==".")
    private var stickX=0f
    private var stickY=0f
    private var steering:Direction?=null
    private val repeatStick=object:Runnable {
        override fun run() {
            val direction=steering ?: return
            if(!isPressed) return
            board.cursor(direction)
            postDelayed(this,90)
        }
    }
    private fun steer(dx:Float,dy:Float) {
        val length=kotlin.math.hypot(dx,dy).coerceAtLeast(18*d)
        stickX=dx/length
        stickY=dy/length
        val direction=stickDirection(dx,dy,6*d)
        if(steering!=direction) {
            removeCallbacks(repeatStick)
            steering=direction
            if(direction!=null) {
                board.cursor(direction)
                if(board.haptics) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                postDelayed(repeatStick,335)
            }
        }
        invalidate()
    }
    private var flashUntil=0L
    private var directSwipe = ""
    private var swipe = ""
    private var drag = CursorDrag(14f * d)
    private val hold = object : Runnable {
        override fun run() {
            if (!isPressed || drag.moved || swipe.isNotEmpty()) return
            if(key.holdAction=="disabled") return
            if (key.holdAction.isNotEmpty()) {
                held=true
                if(board.haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if(key.main==" " && key.holdAction=="Voice") releaseVoice=board.holdVoice()
                else if(key.cursor && key.holdAction=="language") languageHold=true
                else board.holdAction(key.holdAction)
            } else if(key.main=="⇧" && !key.hasWheel) {
                held=true
                matrix=ArrowMatrix(this@FuxiKeyView,board::matrixInput).also { it.open() }
                if(board.haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            } else if (key.main == "⌫" && !key.hasWheel) {
                held = true
                board.action("⌫")
                if(isPressed) postDelayed(this, 65)
            } else if (key.hasWheel && !key.cursor) {
                held = true
                val letters=key.main.startsWith("letters:") && key.more==key.main.drop(8)
                orbit=board.symbolWheel(this@FuxiKeyView,startX,startY,key)
                if(orbit==null) {
                    if(board.haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    if(key.more.isNotEmpty()) board.showGroup(key.more,letters,forceEnglish=letters)
                    else if(digit!=null) orbit=board.expandDigit(this@FuxiKeyView,startX,startY,digit)
                }
            } else if(digit!=null) {
                held=true
                orbit=board.expandDigit(this@FuxiKeyView,startX,startY,digit)
            }
        }
    }

    init {
        isFocusable = true
        contentDescription=spokenLabel()
        if(key.main !in listOf("Spacer","Stick","Trackpad")) setOnClickListener { if(punctuation) board.punctuationTap(key.main) else board.action(key.main) }
        if(key.main=="Spacer") importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun spokenLabel():String {
        val title=key.caption.ifEmpty { Bindings.spoken(key.main,board.label(key.main)) }
        val upper=Bindings.spoken(key.upperAction,board.hint(key.upperAction))
        val lower=Bindings.spoken(key.lowerAction,board.hint(key.lowerAction))
        return listOf(title,upper,lower).filter { it.isNotBlank() }.joinToString("，")
    }

    override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        // Shift and language changes can reuse the same key view.
        info.contentDescription=spokenLabel()
    }

    private var pulseStart=0L
    override fun onDraw(canvas:Canvas) {
        val fx=board.keyMotion
        if(fx==null || pulseStart==0L)drawFace(canvas)
        else fx.draw(this,canvas,pulseStart){ drawFace(canvas) }
    }
    private fun drawFace(canvas:Canvas) {
        val title=directSwipe.ifEmpty { if(key.main==" " && key.caption=="空格" && board.label(" ")=="EN") "EN" else key.caption.ifEmpty { board.label(key.main) } }
        val moving=punctuation && board.movingWords
        val down=if(!shortcut) board.hint(key.lowerAction) else if(key.main=="。") "." else "中英"
        board.painter.drawKey(canvas,key,if(moving) (if(key.main=="，") "←" else "→") else title,
            board.hint(key.upperAction),down,width,height,isPressed || android.os.SystemClock.uptimeMillis()<flashUntil,board.shifted,swipe,stickX,stickY,digit!=null)
        board.stamp(canvas,width,height)
    }

    private fun track(event: MotionEvent) {
        if(tapOnly) return
        val dx = event.x - startX
        val dy = event.y - startY
        if(languageHold && maxOf(abs(dx),abs(dy))>8*d) {
            languageHold=false
            held=false
        }
        if (held) {
            if(matrix!=null) matrix?.move(event)
            else if(orbit!=null) orbit?.move(event)
            else if (key.hasWheel) board.trackGroup(this, event.x, event.y)
            return
        }
        if(key.main=="Stick") { steer(dx,dy); return }
        if(!key.hasWheel && (key.main=="⇧" || key.main=="⌫") &&
            (sliding || abs(dx)>15*d && abs(dx)>abs(dy)*1.3f && swipe.isEmpty())) {
            removeCallbacks(hold)
            sliding=true
            if(key.main=="⇧") {
                val count=if(abs(dx)<12*d) 0 else ((abs(dx)-12*d)/(28*d)).toInt()+1
                val n=if(dx<0) -count else count
                if(steps!=n) {
                    steps=n
                    board.roll(n)
                    if(board.haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
            } else {
                if(steps==0) { deleteX=if(dx>0) -5*d else 5*d; steps=1 }
                while(abs(dx-deleteX)>=20*d) {
                    val forward=dx>deleteX
                    deleteX+=if(forward) 20*d else -20*d
                    board.slideDelete(forward)
                }
            }
            return
        }
        if (key.cursor || key.main=="Trackpad") {
            drag.move(dx, dy, event.eventTime, board::cursor)
            if (drag.moved || maxOf(abs(dx),abs(dy))>8*d) removeCallbacks(hold)
        } else {
            val direction=swipeDirection(dx,dy,d,board.upLevel,board.downLevel)
            if(shortcut && direction==2) {
                removeCallbacks(hold)
                swipe=key.lowerAction
                invalidate()
                return
            }
            val direct=key.directSwipe(direction,board.shifted)
            if(direct.isNotEmpty() || directSwipe.isNotEmpty()) {
                removeCallbacks(hold)
                directSwipe=direct
                swipe=""
                invalidate()
                if(direct.isNotEmpty()) return
            }
            if(key.nineDirections.isNotEmpty()) return
            if(board.glideEnabled && key.main.length==1 && key.main[0] in 'a'..'z' &&
                event.actionMasked==MotionEvent.ACTION_MOVE) {
                if(direction>=0) removeCallbacks(hold)
                return
            }
            if(key.hasWheel && swipe.isEmpty()) {
                if(direction>=0) {
                    orbit=board.symbolWheel(this,startX,startY,key,direction)
                    if(orbit!=null) {
                        removeCallbacks(hold)
                        held=true
                        return
                    }
                }
            }
            val next = key.swipe(dx,dy,d,board.upLevel,board.downLevel)
            if (next.isNotEmpty()) {
                removeCallbacks(hold)
                swipe = next
                invalidate()
            } else if (abs(dx) > 12 * d) removeCallbacks(hold)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if(key.main=="Spacer") return true
        // Minimal keys have no swipe action. Leaving the key cancels even an
        // active delete repeat. Check UP too, since MOVE may be coalesced.
        if(tapOnly && isPressed && (event.actionMasked==MotionEvent.ACTION_MOVE ||
                event.actionMasked==MotionEvent.ACTION_UP) &&
            (event.x < -touchSlop || event.x >= width+touchSlop ||
             event.y < -touchSlop || event.y >= height+touchSlop)) {
            pulseStart=0L
            flashUntil=0
            cancel()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                matrix?.close();matrix=null
                pulseStart=board.keyMotion?.begin(this) ?: 0L
                board.keyDown(usage)
                board.effect(this,false)
                startX = event.x
                startY = event.y
                languageHold=false
                held = false
                directSwipe=""
                swipe = ""
                drag = CursorDrag(14 * d)
                isPressed = true
                flashUntil=android.os.SystemClock.uptimeMillis()+90
                invalidate()
                postInvalidateDelayed(95)
                if (board.haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                board.dismissGroup()
                if((!board.simple || key.main=="⌫" || key.hold.isNotEmpty()) && key.main!="Stick" && key.main!="Trackpad")
                    postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (isPressed) track(event)
            MotionEvent.ACTION_UP -> {
                if (!isPressed) return true
                track(event)
                if(sliding) {
                    val n=steps
                    sliding=false
                    cancel()
                    if(key.main=="⇧") board.roll(n,true)
                    return true
                }
                if(matrix!=null) {
                    val popup=matrix
                    matrix=null
                    cancel()
                    matrix=popup
                    popup?.release()
                    return true
                }
                releaseVoice?.invoke(true)
                releaseVoice=null
                val switchOnRelease=languageHold
                val english=directSwipe
                val menu=orbit
                orbit=null
                cancel()
                when {
                    key.main=="Stick" || key.main=="Trackpad" -> Unit
                    switchOnRelease -> board.action("language")
                    menu!=null -> menu.release()
                    held -> board.releaseGroup()
                    drag.moved -> Unit
                    english.isNotEmpty() && key.nineDirections.isNotEmpty() -> board.nineSwipe(english)
                    english.isNotEmpty() -> board.englishSwipe(english)
                    shortcut && swipe==key.lowerAction -> if(key.main=="。") board.halfStop() else board.action("language")
                    swipe.isNotEmpty() -> board.gestureAction(swipe,swipe==key.lowerAction)
                    abs(event.x - startX) < width && abs(event.y - startY) < height -> {
                        board.effect(this,true,key.main)
                        performClick()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                pulseStart=0L
                flashUntil=0
                cancel()
                board.dismissGroup()
            }
        }
        return true
    }

    fun cancel() {
        releaseVoice?.invoke(false)
        releaseVoice=null
        if(sliding && key.main=="⇧") board.roll(0,true)
        sliding=false
        steps=0
        matrix?.close()
        matrix=null
        directSwipe=""
        orbit?.close()
        orbit=null
        languageHold=false
        isPressed = false
        steering=null
        stickX=0f; stickY=0f
        removeCallbacks(repeatStick)
        removeCallbacks(hold)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        pulseStart=0L
        cancel()
        super.onDetachedFromWindow()
    }
}

internal class KeyPainter(context:android.content.Context,private val simple:Boolean=false,private val palette:PackCaps?=null,private val pattern:PackPattern?=null,template:KeyHtml?=null,
    private val previewColors:List<Int>?=null,previewAtlas:KeyAtlas?=null,previewTarget:String?=null) {
    var polar=false
    private val sheet=previewAtlas ?: template?.let { it.access.atlas(context,it) }
    private val panelTarget=previewTarget ?: template?.panel
    private var atlas=sheet?.takeIf { it.geometry==null }
    fun panel(page:KeyPage,target:String):Bitmap? {
        if(panelTarget==null)return null
        atlas=sheet?.takeIf { panelTarget==target && it.geometry==PanelGeometry.encode(page) }
        return atlas?.bitmap
    }
    private val source=Rect()
    private val target=RectF()
    private val atlasPaint=Paint(Paint.FILTER_BITMAP_FLAG)
    private fun htmlFace(canvas:Canvas,w:Float,h:Float,pressed:Boolean):Boolean {
        if(polar){if(pressed)canvas.drawColor(0x35108896);return true}
        val sheet=atlas ?: return false
        if(sheet.geometry!=null){
            if(pressed){
                atlasPaint.color=0xff18545c.toInt()
                canvas.drawRoundRect(2*d,2*d,w-2*d,h-2*d,8*d,8*d,atlasPaint)
                atlasPaint.color=Color.WHITE
            }
            return true
        }
        source.set(if(pressed)96 else 0,0,if(pressed)192 else 96,96)
        target.set(0f,0f,w,h)
        canvas.drawBitmap(sheet.bitmap,source,target,atlasPaint)
        return true
    }
    private fun htmlInk(pressed:Boolean)=if(polar)0xff153444.toInt() else atlas?.let { if(pressed)it.pressedInk else it.ink }
    private val d=context.resources.displayMetrics.density
    private val prefs=FuxiPrefs(context)
    val skin=KeyboardSkin(prefs,simple,previewColors)
    private val liquid=prefs.flag("liquid",false)
    private val glass=prefs.number("glass",36).coerceIn(15,85)*255/100
    private val corner=prefs.number("radius",9)*d
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val border=prefs.flag("key_border",true)
    private val bare=prefs.flag("key_bare",false)
    private val bold=prefs.flag("key_bold",false)
    private val inverse=prefs.flag("inverse_keys",false)
    private val imageRoot=java.io.File(context.filesDir,"key_icons")
    private val assets=android.util.LruCache<String,Bitmap>(64)
    private data class Fill(val top:Int,val middle:Int,val bottom:Int,val height:Int,val gap:Float)
    private val gradients=android.util.LruCache<Fill,LinearGradient>(96)
    private val icons=mapOf("⌫" to R.drawable.ic_baseline_backspace_24,"↵" to R.drawable.ic_baseline_keyboard_return_24,
        "锁定" to R.drawable.ic_fx_lock,"Edit" to R.drawable.ic_clip_edit,"Home" to R.drawable.ic_fx_home,
        "Cut" to R.drawable.ic_fx_cut,"Copy" to R.drawable.ic_fx_squares,"Paste" to R.drawable.ic_fx_paste,
        "Voice" to R.drawable.ic_fx_mic,"Polish" to R.drawable.ic_fx_spark,"Undo" to R.drawable.ic_fx_undo,
        "Redo" to R.drawable.ic_fx_redo,"End" to R.drawable.ic_fx_end,"Tab" to R.drawable.ic_fx_tab,
        "Sel" to R.drawable.ic_fx_select,"Del" to R.drawable.ic_fx_delete,"language" to R.drawable.ic_fx_lang,
        "Emoji" to R.drawable.ic_fx_emoji,"←" to R.drawable.ic_fx_prev,"→" to R.drawable.ic_fx_next,
        "⇧" to R.drawable.ic_shift,"Clipboard" to R.drawable.ic_clipboard,"Phrases" to R.drawable.ic_phrases,"Layouts" to R.drawable.ic_layout)
        .mapValues { context.getDrawable(it.value)?.mutate() }
    private fun glyphTint(action:String)=when(action) {
        "Voice","Paste","Redo" -> skin.colors[1]
        "Polish","Undo","锁定","Emoji" -> skin.colors[2]
        "Edit","Clipboard","Home","Tab" -> skin.colors[3]
        "Cut","Del","⌫" -> skin.colors[5]
        "Copy","End","Sel","←","→" -> skin.colors[0]
        "language","Phrases","Layouts" -> skin.colors[6]
        else -> skin.muted
    }
    private fun picture(id:String):Bitmap? {
        if(previewColors!=null || id.length!=32 || id.any { it !in "0123456789abcdef" }) return null
        return assets.get(id) ?: BitmapFactory.decodeFile(java.io.File(imageRoot,"$id.png").path)?.also { assets.put(id,it) }
    }
    // KeyPainter is recreated when the input view starts, including after a theme change.
    private val simpleTones=if(simple) IntArray(8){ i -> previewColors?.get(when(i){5->3;6->0;7->2;else->i}) ?: prefs.simpleColor(i) } else IntArray(0)
    private fun styleFor(key:Key)=palette?.let { it.styles[key.main] ?: it.base }
    private fun simpleKey(canvas:Canvas,key:Key,title:String,w:Float,h:Float,pressed:Boolean) {
        val x=w/2
        val light=key.main==" " || key.main.startsWith("letters:") ||
            (key.main.length==1 && (key.main[0].isLetterOrDigit() || key.main[0] in "，。."))
        val gap=2*d
        val caps=styleFor(key)
        val r=minOf((caps?.radius ?: 6)*d,w*.5f,h*.5f)
        if(!htmlFace(canvas,w,h,pressed)){
            paint.color=simpleTones[6]
            canvas.drawRoundRect(gap,4*d,w-gap,h-2*d,r,r,paint)
            paint.color=caps?.let { if(pressed) it.pressed else it.face } ?: when { pressed->simpleTones[5]; light->skin.surface; else->simpleTones[3] }
            canvas.drawRoundRect(gap,3*d,w-gap,h-3*d,r,r,paint)
        }
        val ink=htmlInk(pressed) ?: caps?.let { if(pressed)it.pressedInk else it.ink } ?: skin.ink
        val icon=if(key.caption.isEmpty())icons[key.main] else null
        if(icon!=null){
            val radius=minOf(12*d,w*.31f,h*.26f).toInt()
            icon.setBounds(x.toInt()-radius,(h/2).toInt()-radius,x.toInt()+radius,(h/2).toInt()+radius)
            icon.setTint(ink)
            icon.draw(canvas)
            return
        }
        fun text(value:String,y:Float,size:Float,color:Int){
            paint.color=color
            paint.textSize=minOf(size*d,h*.4f)
            val width=paint.measureText(value)
            if(width>w-7*d)paint.textSize*=(w-7*d).coerceAtLeast(d)/width
            canvas.drawText(value,x,y-(paint.ascent()+paint.descent())/2,paint)
        }
        if(key.up.isNotEmpty())text(key.up,h*.22f,10f,simpleTones[7])
        text(title,h*(if(key.up.isEmpty()) .5f else .61f),
            if(key.main==" ") 13f else if(title.length==1) 21f else 16f,ink)
    }

    private val decoration=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val badge=android.graphics.RectF()
    fun drawKey(canvas:Canvas,key:Key,mainText:String,upText:String,downText:String,
                width:Int,height:Int,isPressed:Boolean=false,shifted:Boolean=false,swipe:String="",
                stickX:Float=0f,stickY:Float=0f,digitMenu:Boolean=false) {
        drawBase(canvas,key,mainText,upText,downText,width,height,isPressed,shifted,swipe,stickX,stickY,digitMenu)
        val style=pattern ?: palette?.pattern ?: return
        if(key.main=="Spacer")return
        style.icons[key.main]?.let { icon ->
            val size=minOf(16*d,width*.24f,height*.24f)
            val right=width-4*d
            val bottom=height-5*d
            badge.set(right-size,bottom-size,right,bottom)
            decoration.color=Color.WHITE
            canvas.drawBitmap(icon,null,badge,decoration)
        }
        val pressed=isPressed || (shifted && key.main=="⇧")
        val mark=(if(pressed)style.pressedMarks[key.main] else null) ?: style.marks[key.main] ?: return
        decoration.color=style.tint ?: styleFor(key)?.let { if(pressed)it.pressedInk else it.ink } ?: skin.ink
        decoration.textSize=minOf(11*d,width*.2f,height*.2f)
        canvas.drawText(mark,4*d,height-6*d,decoration)
    }

    private fun drawBase(canvas:Canvas,key:Key,mainText:String,upText:String,downText:String,
                width:Int,height:Int,isPressed:Boolean=false,shifted:Boolean=false,swipe:String="",
                stickX:Float=0f,stickY:Float=0f,digitMenu:Boolean=false) {
        if(key.main=="Spacer") return
        if(simple && key.main!="Stick") return simpleKey(canvas,key,mainText,width.toFloat(),height.toFloat(),isPressed || (shifted && key.main=="⇧"))
        val w=width.toFloat()
        val h=height.toFloat()
        val cx=w/2
        val cy=h/2
        val gap=minOf(2.65f*d,w*.077f,h*.07f)
        val caps=styleFor(key)
        val radius=minOf(caps?.radius?.times(d) ?: corner,w*.27f,h*.27f)
        val pushed=isPressed || (key.main=="⇧" && shifted)
        val colored=pushed || key.main=="↵"
        val special=key.main.length>1 || key.main in listOf("⌫","⇧"," ","+","-","*","/")
        val color=when(key.main) {
            "⌫","Del" -> skin.colors[5]
            "⇧","ABC","123","Undo","Redo" -> skin.colors[2]
            "Clipboard","Cut","Copy","Paste","Phrases" -> skin.colors[3]
            "+","-","*","/","Home","End" -> skin.colors[0]
            else -> skin.accent
        }
        val face=caps?.let { if(pushed) it.pressed else it.face } ?: if(isPressed && (key.main=="↵" || key.main=="⇧" && shifted))
            skin.mix(skin.primary,skin.onPrimary,.28f) else if(colored) skin.primary else skin.mix(skin.surface,if(special) color else skin.accent,if(special) .09f else .025f)
        val alpha=if(colored) 255 else if(liquid)glass else skin.opacity
        val top=skin.alpha(skin.mix(face,Color.WHITE,(if(skin.dark) .18f else .38f)*skin.depth),alpha)
        val bottom=skin.alpha(skin.mix(face,if(colored) Color.BLACK else if(special) color else skin.accent,
            (if(colored) .20f else .08f)*skin.depth),alpha)
        paint.style=Paint.Style.FILL
        if(!htmlFace(canvas,w,h,pushed) && (!bare || pushed)) {
            paint.color=if(liquid)0x16000000 else skin.alpha(if(skin.dark) Color.BLACK else 0xff1f3851.toInt(),minOf(alpha/2,if(skin.dark) 80 else 37))
            if(border && !bare) canvas.drawRoundRect(gap,gap+1.25f*d,w-gap,h-gap+1.25f*d,radius,radius,paint)
            paint.color=Color.WHITE
            val fill=Fill(top,skin.alpha(face,alpha),bottom,height,gap)
            paint.shader=gradients.get(fill) ?: LinearGradient(0f,gap,0f,h-gap,
                intArrayOf(top,fill.middle,bottom),floatArrayOf(0f,.65f,1f),Shader.TileMode.CLAMP)
                .also { gradients.put(fill,it) }
            canvas.drawRoundRect(gap,gap,w-gap,h-gap,radius,radius,paint)
            paint.shader=null
            paint.style=Paint.Style.STROKE
            if(liquid){
                paint.strokeWidth=1.45f*d
                paint.shader=LinearGradient(0f,gap,w,h,intArrayOf(0xceffffff.toInt(),0x28ffffff,skin.alpha(color,85),0x90ffffff.toInt()),null,Shader.TileMode.CLAMP)
                if(border && !bare) canvas.drawRoundRect(gap,gap,w-gap,h-gap,radius,radius,paint)
                paint.shader=null
                paint.style=Paint.Style.FILL
                paint.shader=LinearGradient(0f,gap,0f,h-gap,intArrayOf(0x48ffffff,0x04ffffff,0x00ffffff,skin.alpha(color,43)),floatArrayOf(0f,.29f,.7f,1f),Shader.TileMode.CLAMP)
                canvas.drawRoundRect(gap,gap,w-gap,h-gap,radius,radius,paint)
                paint.shader=null
                paint.style=Paint.Style.STROKE
            }
            if(border && !bare){
            paint.color=if(digitMenu) skin.alpha(skin.accent,65) else skin.edge
            paint.strokeWidth=.65f*d
            canvas.drawRoundRect(gap,gap,w-gap,h-gap,radius,radius,paint)
            if(skin.depth>0 && w>2*(gap+radius)) {
                paint.color=skin.alpha(Color.WHITE,((if(skin.dark) 64 else 185)*skin.depth).toInt())
                canvas.drawLine(gap+radius,gap+.55f*d,w-gap-radius,gap+.55f*d,paint)
            }
            }
        }
        paint.style=Paint.Style.FILL
        val fg=if(colored && (!bare || pushed)) skin.onPrimary else if(special && key.main!=" ") color else skin.ink
        if(key.main=="Stick") {
            val r=minOf(cx,cy)-gap-2*d
            if(r<=0) return
            paint.color=skin.mix(skin.base,skin.accent,.08f)
            canvas.drawCircle(cx,cy,r,paint)
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=1.55f*d
            paint.strokeCap=Paint.Cap.ROUND
            paint.strokeJoin=Paint.Join.ROUND
            paint.color=skin.accent
            canvas.save()
            repeat(4) {
                canvas.drawLine(cx-.104f*r,cy-.71f*r,cx,cy-.81f*r,paint)
                canvas.drawLine(cx,cy-.81f*r,cx+.104f*r,cy-.71f*r,paint)
                canvas.rotate(90f,cx,cy)
            }
            canvas.restore()
            paint.style=Paint.Style.FILL
            val x=cx+stickX*r*.40f
            val y=cy+stickY*r*.40f
            paint.color=0x46000000
            canvas.drawCircle(x,y+d,.495f*r,paint)
            paint.color=skin.accent
            canvas.drawCircle(x,y,.485f*r,paint)
            paint.color=skin.mix(skin.base,skin.accent,.30f)
            canvas.drawCircle(x,y,.397f*r,paint)
            paint.color=skin.accent
            canvas.drawCircle(x,y,.127f*r,paint)
            return
        }
        fun draw(text:String,x:Float,y:Float,size:Float,bright:Boolean=false) {
            if(text.isEmpty()) return
            paint.color=when {
                polar || atlas!=null -> htmlInk(pushed) ?: skin.ink
                caps!=null -> if(pushed)caps.pressedInk else caps.ink
                bright || (colored && (!bare || pushed)) -> skin.onPrimary
                y==cy || (key.main=="分词" || key.main=="锁定") -> fg
                else -> skin.muted
            }
            paint.typeface=if(y==cy && special) Typeface.create("sans-serif-medium",Typeface.NORMAL) else Typeface.DEFAULT
            paint.isFakeBoldText=bold
            paint.textSize=size
            val tw=paint.measureText(text)
            val available=(w-2*gap-if(key.cursor && key.caption.isEmpty() && w>52*d && x==cx) 32*d else 2*d).coerceAtLeast(d)
            if(tw>available) paint.textSize*=available/tw
            canvas.drawKeyInk(text,x,y-(paint.ascent()+paint.descent())/2,paint,inverse)
        }
        val hint=minOf(10f*d,h*.148f)
        val main=if(special && mainText.length>1) minOf(17f*d,h*.34f) else minOf(24f*d,h*.405f)
        val bitmap=picture(key.image)
        val arrow=(mainText=="←" || mainText=="→") && (key.main=="，" || key.main=="。")
        val icon=when {
            arrow -> icons[mainText]
            key.caption.isEmpty() || key.caption==Bindings.names[key.main] || key.caption=="向后删" -> icons[key.main]
            else -> null
        }
        val directions=key.nineDirections
        when {
            directions.isNotEmpty() && bitmap==null && key.caption.isEmpty() &&
                key.upperCaption==null && key.lowerCaption==null -> {
                val legends=directions.uppercase()
                val size=minOf(h*.214f,w*.19f,17*d)
                draw(legends[0].toString(),w*.21f,cy,size)
                draw(legends[1].toString(),cx,h*.236f,size)
                draw(legends[2].toString(),w*.79f,cy,size)
                draw(legends[3].toString(),cx,h*.764f,size)
                val center=if(mainText.length==1) mainText.uppercase() else key.up.takeUnless { it in legends }.orEmpty()
                if(center.isNotEmpty()) draw(center,cx,cy,size*.89f)
                else {
                    paint.color=if(colored) skin.onPrimary else skin.accent
                    canvas.drawCircle(cx,cy,size*.13f,paint)
                }
                return
            }
            bitmap!=null && !arrow -> {
                val halfH=h*if(upText.isEmpty() && downText.isEmpty() && key.upperCaption.isNullOrEmpty() && key.lowerCaption.isNullOrEmpty()) .37f else .225f
                val ratio=minOf((cx-gap-1*d).coerceAtLeast(1f)/bitmap.width,halfH/bitmap.height)
                val x=bitmap.width*ratio
                val y=bitmap.height*ratio
                paint.color=Color.WHITE
                canvas.drawBitmap(bitmap,null,RectF(cx-x,cy-y,cx+x,cy+y),paint)
            }
            icon!=null -> {
                val r=minOf(main*.58f,w*.32f)
                icon.setTint(htmlInk(pushed) ?: caps?.let { if(pushed)it.pressedInk else it.ink } ?: if(colored && (!bare || pushed)) skin.onPrimary else glyphTint(if(arrow) mainText else key.main))
                icon.setBounds((cx-r).toInt(),(cy-r).toInt(),(cx+r).toInt(),(cy+r).toInt())
                icon.draw(canvas)
            }
            (key.main=="分词" || key.main=="锁定") && mainText.length==2 && w<32*d -> {
                draw(mainText.take(1),cx,h*.36f,main*.63f)
                draw(mainText.takeLast(1),cx,h*.64f,main*.63f)
            }
            else -> draw(mainText,cx,cy,main)
        }
        fun legend(action:String,caption:String?,fallback:String,y:Float) {
            val glyph=if(caption==null) icons[action] else null
            val active=swipe==action && isPressed
            if(glyph==null) { draw(caption ?: fallback,cx,y,hint,active);return }
            val r=minOf(h*.106f,8*d,w*.31f)
            glyph.setTint(if(colored || active) skin.onPrimary else glyphTint(action))
            glyph.setBounds((cx-r).toInt(),(y-r).toInt(),(cx+r).toInt(),(y+r).toInt())
            glyph.draw(canvas)
        }
        legend(key.upperAction,key.upperCaption,upText,.185f*h)
        legend(key.lowerAction,key.lowerCaption,downText,.815f*h)
        if(key.cursor && key.caption.isEmpty() && w>52*d) {
            draw("←",gap+11*d,cy,hint*1.4f)
            draw("→",w-gap-11*d,cy,hint*1.4f)
        }
    }
}
