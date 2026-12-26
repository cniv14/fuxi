package cn.fuxi.input.fuxi

import android.graphics.*
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.HapticFeedbackConstants
import android.widget.PopupWindow
import android.view.WindowManager
import kotlin.math.*

/** The original press stays with the key. Number menus also accept subsequent taps. */
internal class Orbit(private val anchor:View,private val labels:List<String>,private val prefs:FuxiPrefs,
                     private val hints:List<String> = emptyList(),private val angles:List<Float>?=null,
                     private val toneIndex:Int = -1,private val tones:String="",
                     private val numbers:List<List<String>> = emptyList(),private val digit:Int = -1,
                     private val choose:(Int)->Unit):View(anchor.context) {
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER }
    private val popup=PopupWindow(this,0,0,false).apply {
        if(Build.VERSION.SDK_INT>=29) setIsLaidOutInScreen(true)
        isClippingEnabled=false
        isTouchable=numbers.isNotEmpty()
        if(isTouchable) {
            isOutsideTouchable=true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }
        animationStyle=0
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    private val skin=KeyboardSkin(prefs)
    private val travelScale=wheelTravel(prefs.number("wheel_travel",100))
    private lateinit var fan:WheelFan
    val showing get()=popup.isShowing
    private var categories=emptyList<WheelSlice>()
    private var variants=emptyList<WheelSlice>()
    private var category=-1
    private var variant=-1
    private var originX=0f
    private var originY=0f
    private var toneOpen=false
    private var tone=-1
    private var quick=false
    private var openedAt=0L
    private var active=-1
    private val touch=FloatArray(2)
    fun open(x:Float,y:Float,initial:Int = -1):Boolean {
        if(!anchor.isAttachedToWindow || labels.isEmpty()) return false
        val point=IntArray(2)
        anchor.getLocationOnScreen(point)
        touch[0]=point[0]+x
        touch[1]=point[1]+y
        val frame=Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        // Leave the system gesture area and cutouts clear, including in landscape.
        val root=anchor.rootView
        val insets=androidx.core.view.ViewCompat.getRootWindowInsets(root)?.getInsets(
            androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
        val pos=IntArray(2)
        root.getLocationOnScreen(pos)
        if(root.width>0) {
            frame.left=max(frame.left,pos[0]+(insets?.left ?: 0))
            frame.right=min(frame.right,pos[0]+root.width-(insets?.right ?: 0))
        }
        if(root.height>0) frame.bottom=min(frame.bottom,pos[1]+root.height-(insets?.bottom ?: 0))
        frame.top=max(frame.top,insets?.top ?: 0)
        frame.inset(ceil(3*d).toInt(),ceil(3*d).toInt())
        if(frame.isEmpty) return false
        val centers=angles ?: List(labels.size) { it*360f/labels.size }
        fan=wheelFan(touch[0],touch[1],d,prefs.number("wheel_scale",100),prefs.number("wheel_dx",0),
            prefs.number("wheel_dy",0),frame.left,frame.top,frame.right,frame.bottom,centers,toneIndex,numbers.isNotEmpty())
        if(numbers.isNotEmpty()) categories=fan.numberRing(labels.size,true)
        val extent=fan.radius*(if(toneIndex>=0) 1.46f else 1f)
        var left=max(frame.left,floor(fan.cx-extent).toInt())
        var top=max(frame.top,floor(fan.cy-extent).toInt())
        originX=fan.cx-left
        originY=fan.cy-top
        popup.width=min(frame.right,ceil(fan.cx+extent).toInt())-left
        popup.height=min(frame.bottom,ceil(fan.cy+extent).toInt())-top
        if(Build.VERSION.SDK_INT<29) {
            val local=IntArray(2)
            anchor.getLocationInWindow(local)
            left+=local[0]-point[0]
            top+=local[1]-point[1]
        }
        openedAt=SystemClock.uptimeMillis()
        active=initial
        quick=initial>=0
        try { popup.showAtLocation(anchor,Gravity.LEFT or Gravity.TOP,left,top) }
        catch(_:WindowManager.BadTokenException) { return false }
        if(prefs.flag("haptics")) anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if(prefs.flag("glow",false)) {
            pivotX=originX; pivotY=originY
            scaleX=.82f; scaleY=.82f; alpha=.1f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(115).start()
        }
        return true
    }
    fun move(event:MotionEvent) {
        if(!popup.isShowing) return
        val dx=event.rawX-touch[0]
        val dy=event.rawY-touch[1]
        if(numbers.isNotEmpty()) {
            if(hypot(dx,dy)<6*d) { numberMove(0f,0f); return }
            numberMove(dx/travelScale+touch[0]-fan.cx,dy/travelScale+touch[1]-fan.cy)
            return
        }
        val travel=hypot(dx,dy)
        if(travel<max(3*d,6*d*travelScale)) {
            quick=false
            toneOpen=false
            select(-1)
            return
        }
        val x=dx/travelScale+touch[0]-fan.cx
        val y=dy/travelScale+touch[1]-fan.cy
        val fraction=hypot(x,y)/fan.radius
        if(quick && (event.eventTime-openedAt<85 || travel<fan.radius*.41f*travelScale)) {
            select(if(abs(dx)>abs(dy)) (if(dx>0) 1 else 3) else (if(dy<0) 0 else 2))
            return
        }
        quick=false
        val angle=wheelAngle(x,y)
        val slot=fan.hit(angle,fraction)
        if(toneIndex>=0 && slot==toneIndex) toneOpen=true
        if(toneOpen && fraction>=1f) {
            val mark=if(fraction>1.75f) -1 else fan.tones.indexOfFirst { it.contains(angle) }
            select(if(mark<0) -1 else toneIndex,mark)
        } else {
            toneOpen=slot>=0 && slot==toneIndex
            select(slot)
        }
    }
    private fun numberMove(x:Float,y:Float) {
        val angle=wheelAngle(x,y)
        val reach=hypot(x,y)/fan.radius
        val wasCancel=cancelNumber
        cancelNumber=category>=0 && reach<.22f || reach>1.12f
        val preview=category<0 && reach in .55f..1f
        val group=categories.numberHit(angle,if(preview) .4f else reach)
        val previous=category
        val old=variant
        if(group>=0 && group!=category) {
            category=group
            variants=fan.numberRing(numbers[group].size,false)
        }
        variant=if(preview) -1 else variants.numberHit(angle,reach)
        if(category!=previous || old!=variant || wasCancel!=cancelNumber) {
            if(prefs.flag("haptics") && (category!=previous || variant>=0))
                anchor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            contentDescription=description()
            invalidate()
        }
    }
    private var previewTap=false
    private var downX=0f
    private var downY=0f
    private val tapSlop=android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var cancelNumber=false
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(numbers.isEmpty()) return false
        val x=event.x-originX
        val y=event.y-originY
        when(event.actionMasked) {
            MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_OUTSIDE -> close()
            MotionEvent.ACTION_DOWN -> {
                downX=x
                downY=y
                previewTap=category<0 && hypot(x,y)/fan.radius in .55f..1f
                numberMove(x,y)
            }
            MotionEvent.ACTION_MOVE -> {
                if(previewTap && hypot(x-downX,y-downY)>tapSlop) previewTap=false
                if(!previewTap) numberMove(x,y)
            }
            MotionEvent.ACTION_UP -> {
                if(previewTap && category>=0 && hypot(x-downX,y-downY)<=tapSlop) return true
                numberMove(x,y)
                if(variant>=0) release()
                else if(categories.numberHit(wheelAngle(x,y),hypot(x,y)/fan.radius)<0) close()
            }
        }
        return true
    }
    fun release() {
        if(numbers.isEmpty()) { close(true); return }
        if(cancelNumber) { close(); return }
        if(variant>=0 && showing) {
            val index=numbers.take(category).sumOf { it.size }+variant
            close()
            choose(index)
        }
    }
    private fun description():String=when {
        cancelNumber -> "取消"
        variant>=0 -> numbers[category][variant]
        category>=0 -> labels[category]
        numbers.isNotEmpty() -> digit.toString()
        tone>=0 && labels[toneIndex]=="更多" -> tones[tone].toString()
        tone>=0 -> tones[tone].toString()+" · "+"一二三四"[tone]+"声"
        else -> hints.getOrNull(active) ?: labels.getOrNull(active) ?: "取消"
    }
    private fun select(choice:Int,mark:Int = -1) {
        if(active==choice && tone==mark) return
        active=choice
        tone=mark
        contentDescription=description()
        if(active>=0 && prefs.flag("haptics")) anchor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        invalidate()
    }
    fun close(accept:Boolean=false) {
        val result=if(tone>=0) labels.size+tone else active
        active=-1
        tone=-1
        popup.dismiss()
        if(accept && result>=0 && result!=toneIndex) choose(result)
    }
    private val inverse=prefs.flag("inverse_keys",false)
    private fun inkText(canvas:Canvas,text:String,x:Float,y:Float,brush:Paint){
        if(inverse && android.os.Build.VERSION.SDK_INT>=29){
            val previous=brush.color
            brush.color=Color.WHITE
            brush.blendMode=BlendMode.DIFFERENCE
            canvas.drawText(text,x,y,brush)
            brush.blendMode=BlendMode.SRC_OVER
            brush.color=previous
        }else canvas.drawText(text,x,y,brush)
    }
    override fun onDraw(canvas:Canvas) {
        val r=fan.radius
        canvas.translate(originX,originY)
        val depth=skin.depth
        val base=prefs.number("wheel_bg",skin.mix(skin.base,skin.surface,.35f))
        val face=prefs.number("wheel_bg",skin.mix(skin.surface,skin.accent,.075f))
        val selectedBg=prefs.number("wheel_highlight",skin.primary)
        val normalInk=prefs.number("wheel_fg",skin.ink)
        val glass=prefs.flag("glass_wheel",prefs.flag("liquid",false))
        val opacity=if(glass)prefs.number("glass",36).coerceIn(15,85)*255/100 else prefs.number("wheel_alpha",96).coerceIn(40,100)*255/100
        val spacing=prefs.number("wheel_gap",1).coerceIn(0,8)
        val line=prefs.number("wheel_line",1).coerceIn(0,4)
        val rim=RectF(-r,-r,r,r)
        paint.style=Paint.Style.FILL
        paint.color=skin.alpha(base,if(glass)opacity/2 else opacity)
        canvas.drawArc(rim,fan.start-90f,fan.sweep,true,paint)
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=d
        paint.color=skin.alpha(skin.accent,104)
        canvas.drawArc(rim,fan.start-90f,fan.sweep,false,paint)
        val normal=if(glass)LinearGradient(0f,-r,0f,r,
            intArrayOf(Color.WHITE,face,skin.mix(face,skin.accent,.25f),Color.WHITE),
            floatArrayOf(0f,.27f,.79f,1f),Shader.TileMode.CLAMP) else LinearGradient(0f,-r,0f,r,
            skin.mix(face,Color.WHITE,depth*if(skin.dark) .14f else .58f),
            skin.mix(face,skin.accent,.12f*depth),Shader.TileMode.CLAMP)
        val accent=if(category>=0) skin.colors[category] else skin.accent
        val secondary=RadialGradient(0f,0f,r,face,skin.mix(face,accent,.26f*depth),Shader.TileMode.CLAMP)
        fun slice(s:WheelSlice,title:String,selected:Boolean) {
            val offset=s.middle*r
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=(s.outer-s.inner)*r
            paint.color=Color.WHITE
            val activeColor=if(title=="忘记") skin.mix(selectedBg,0xffbe2948.toInt(),.84f) else selectedBg
            paint.alpha=if(selected) (if(glass)220 else 255) else opacity
            paint.shader=when {
                selected -> LinearGradient(0f,-r,0f,r,skin.mix(activeColor,Color.WHITE,.08f*depth),
                    skin.mix(activeColor,Color.BLACK,.12f*depth),Shader.TileMode.CLAMP)
                glass -> normal
                s.inner>=1f || numbers.isNotEmpty() && s.inner>.54f -> secondary
                else -> normal
            }
            val gap=min(spacing*1.2f,s.width*.23f)
            canvas.drawArc(RectF(-offset,-offset,offset,offset),s.start-90f+gap,s.width-2*gap,false,paint)
            paint.shader=null
            paint.strokeWidth=(if(selected) 2*d else .8f*d)*line
            paint.color=if(glass && line>0)0x88ffffff.toInt() else skin.alpha(if(selected) selectedBg else normalInk,if(line==0)0 else if(selected) 225 else 46)
            val edge=s.outer*r-d
            canvas.drawArc(RectF(-edge,-edge,edge,edge),s.start-90f+gap,s.width-2*gap,false,paint)
            paint.style=Paint.Style.FILL
            paint.typeface=if(selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            paint.color=if(!selected) normalInk else if(androidx.core.graphics.ColorUtils.calculateLuminance(activeColor)>.18) Color.BLACK else Color.WHITE
            val a=(s.angle-90f)*PI/180
            paint.textSize=r*when {
                numbers.isNotEmpty() -> if(s.inner>.54f) .17f else .108f
                title.length==1 -> .213f
                else -> .15f
            }
            val limit=min((s.outer-s.inner)*r*.94f,offset*s.width*.014f)
            val span=paint.measureText(title)
            if(span>limit) paint.textSize*=limit/span
            inkText(canvas,title,cos(a).toFloat()*offset,sin(a).toFloat()*offset-(paint.ascent()+paint.descent())/2,paint)
        }
        if(numbers.isEmpty()) {
            for((i,s) in fan.slices.withIndex()) slice(s,labels[i],active==i)
        } else {
            for((i,s) in categories.withIndex()) slice(s,labels[i],category==i)
            for((i,s) in variants.withIndex()) slice(s,numbers[category][i],variant==i)
            if(category<0) {
                // Each example opens its matching category on tap.
                for((i,s) in categories.withIndex()) {
                    paint.color=skin.colors[i]
                    paint.textSize=r*.165f
                    val angle=Math.toRadians((s.angle-90).toDouble())
                    inkText(canvas,numbers[i].first(),cos(angle).toFloat()*r*.76f,
                        sin(angle).toFloat()*r*.76f-(paint.ascent()+paint.descent())/2,paint)
                }
            }
        }
        if(toneOpen) for((i,s) in fan.tones.withIndex()) slice(s,tones[i].toString(),tone==i)
        val lines=description().split('\n')
        val half=minOf(r*(if(numbers.isEmpty()) .34f else .17f),width*.45f)
        val h=minOf(if(lines.size>1) r*.17f else r*.11f,height*.45f)
        val cx=originX.coerceIn(half,width-half)-originX
        val cy=originY.coerceIn(h,height-h)-originY
        paint.typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        paint.color=skin.mix(skin.surface,accent,.12f)
        canvas.drawRoundRect(cx-half,cy-h,cx+half,cy+h,h*.6f,h*.6f,paint)
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=d
        paint.color=skin.alpha(skin.accent,95)
        canvas.drawRoundRect(cx-half,cy-h,cx+half,cy+h,h*.6f,h*.6f,paint)
        paint.style=Paint.Style.FILL
        paint.color=skin.ink
        for((index,line) in lines.withIndex()) {
            paint.textSize=.138f*r
            val length=paint.measureText(line)
            if(length>half*1.9f) paint.textSize*=half*1.9f/length
            val y=cy+(index-(lines.size-1)*.5f)*r*.155f
            inkText(canvas,line,cx,y-(paint.ascent()+paint.descent())/2,paint)
        }
    }
}

/** A non-touchable overlay lets a letter reach codes above the IME window. */
internal class KeyEffects(private val host:View,private val skin:()->KeyboardSkin,private val target:()->PointF?) {
    private data class Pulse(val x:Float,val y:Float,val time:Long,val title:String,var end:PointF?=null)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER; typeface=Typeface.DEFAULT_BOLD }
    private val active=ArrayList<Pulse>()
    private val d=host.resources.displayMetrics.density
    private val pos=IntArray(2)
    private val layer=object:View(host.context) {
        override fun onDraw(canvas:Canvas) { drawFlights(canvas) }
    }
    private val window=PopupWindow(layer,0,0,false).apply {
        if(Build.VERSION.SDK_INT>=29) setIsLaidOutInScreen(true)
        isClippingEnabled=false
        isTouchable=false
        animationStyle=0
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    fun clear() {
        active.clear()
        window.dismiss()
    }
    fun emit(source:View,title:String) {
        if(!host.isAttachedToWindow) return
        source.getLocationOnScreen(pos)
        if(active.size>=16) active.removeAt(0)
        active.add(Pulse(pos[0]+source.width/2f,pos[1]+source.height/2f,SystemClock.uptimeMillis(),title))
        if(!window.isShowing) {
            host.getLocationOnScreen(pos)
            val extra=min(pos[1],(120*d).toInt()).coerceAtLeast(0)
            if(Build.VERSION.SDK_INT<29) host.getLocationInWindow(pos)
            window.width=host.width
            window.height=host.height+extra
            try { window.showAtLocation(host,Gravity.TOP or Gravity.LEFT,pos[0],pos[1]-extra) }
            catch(_:WindowManager.BadTokenException) { active.clear(); return }
        }
        layer.postInvalidateOnAnimation()
    }
    private fun drawFlights(canvas:Canvas) {
        val colors=skin()
        val now=SystemClock.uptimeMillis()
        val aim=target()
        layer.getLocationOnScreen(pos)
        canvas.translate(-pos[0].toFloat(),-pos[1].toFloat())
        val it=active.iterator()
        while(it.hasNext()) {
            val p=it.next()
            val t=(now-p.time)/335f
            if(t>=1f) { it.remove(); continue }
            val fade=minOf(1f,(1-t)*4)
            if(p.title.isEmpty()) {
                paint.style=Paint.Style.STROKE
                paint.strokeWidth=d*(2.8f-2*t)
                paint.color=colors.alpha(colors.accent,(165*(1-t)).toInt())
                canvas.drawCircle(p.x,p.y,d*(8+48*t),paint)
                paint.style=Paint.Style.FILL
                repeat(7) { i ->
                    val a=i*2*PI/7+t*.65f
                    val dist=(9+36*t)*d
                    canvas.drawCircle(p.x+dist*cos(a).toFloat(),p.y+dist*sin(a).toFloat(),2.1f*d*(1-t),paint)
                }
                continue
            }
            if(aim!=null && (p.end==null || t<.60f)) p.end=aim
            val end=p.end ?: continue
            val speed=1-(1-t)*(1-t)
            val x=p.x+(end.x-p.x)*speed+sin(t*PI).toFloat()*9*d
            val y=p.y+(end.y-p.y)*speed
            canvas.save()
            canvas.translate(x,y)
            canvas.rotate(8*sin(t*2*PI).toFloat())
            paint.textSize=(20-7*t)*d
            val w=paint.measureText(p.title)/2+(8-3*t)*d
            val h=(15-6*t)*d
            paint.color=colors.alpha(colors.primary,(245*fade).toInt())
            canvas.drawRoundRect(-w,-h,w,h,h*.68f,h*.68f,paint)
            paint.color=colors.alpha(colors.onPrimary,(255*fade).toInt())
            canvas.drawText(p.title,0f,-(paint.ascent()+paint.descent())/2,paint)
            canvas.restore()
        }
        if(active.isNotEmpty()) layer.postInvalidateOnAnimation()
        else layer.post { if(active.isEmpty()) window.dismiss() }
    }
}
