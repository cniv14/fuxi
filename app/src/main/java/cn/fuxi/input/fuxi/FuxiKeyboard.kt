package cn.fuxi.input.fuxi

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.fuxi.R
import cn.fuxi.input.FuxiInputMethodService
import android.os.SystemClock

internal class FuxiKeyboard(private val ime:FuxiInputMethodService) : LinearLayout(ime) {
    companion object {
        fun clipAllowed(info:EditorInfo)=permitsHistory(info) || (
            info.imeOptions and 0x1000000==0 && info.inputType and InputType.TYPE_MASK_CLASS==InputType.TYPE_CLASS_NUMBER &&
            info.inputType and InputType.TYPE_MASK_VARIATION!=InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        fun permitsHistory(info:EditorInfo)=supports(info) &&
            info.imeOptions and 0x1000000 == 0 &&
            info.inputType and InputType.TYPE_MASK_VARIATION!=InputType.TYPE_TEXT_VARIATION_URI
        fun supports(info: EditorInfo): Boolean {
            if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
            return when (info.inputType and InputType.TYPE_MASK_VARIATION) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> false
                else -> true
            }
        }
    }

    private val prefs = FuxiPrefs(ime)
    val scene=LiquidScene(ime)
    private var canAnimate=false
    private val d = resources.displayMetrics.density
    private fun dp(value: Int) = (value * d + .5f).toInt()
    private val strip = LinearLayout(ime)
    private val rows = LinearLayout(ime).apply { orientation = VERTICAL }
    private val keys = mutableListOf<FuxiKeyView>()
    private val files=FuxiFiles(ime)
    private val profile=Profile.get(ime)
    private var selection=listOf(Mode("Pinyin","白霜全拼",Scheme.Pinyin))
    private var focus=-1
    private var typing=TypingMode()
    private var nextDoubleClose=false
    private var nextSingleClose=false
    private var lastDecodeMs=0L
    private var editing=false
    private val usage=mutableMapOf<KeyUsage,Int>()
    private val flushUsage=Runnable {
        if(usage.isNotEmpty()) {
            profile.countKeys(usage.toMap())
            usage.clear()
        }
    }
    fun keyDown(key:KeyUsage) {
        if(floating!=null && searchPanel==null) closeFloat()
        if(!personal || !prefs.flag("stats")) return
        if(usage.isEmpty()) postDelayed(flushUsage,750)
        usage[key]=(usage[key] ?: 0)+1
    }
    private val custom get()=selection.any { it.root!=null }
    private var direct=false
    private var latin=false
    private val literalInput get()=direct || latin
    private val spaceOnly get()=!direct && !pure && searchPanel==null && prefs.flag("space_only_commit",false)
    private fun roomFor(keys:Int,extraChars:Int=1):Boolean{
        val locked=fixed.sumOf{it.text.codePointCount(0,it.text.length)}
        val tail=choices?.text.orEmpty()
        val size=locked+tail.codePointCount(0,tail.length)
        if(groups.size+keys<=MAX_SENTENCE_KEYS && size+extraChars<=128)return true
        toast("整句已达上限，请按空格确认或退格修改")
        return false
    }
    // Literal segments never become dictionary queries or reopen as Chinese codes.
    private fun stageLiteral(text:String){
        if(text.isEmpty())return
        if(waiting || resolvingGlide){deferredInput.add { stageLiteral(text) };return}
        if(!roomFor(text.length,text.codePointCount(0,text.length)))return
        if(pending.isNotEmpty())commit()
        var at=0
        while(at<text.length){
            val end=text.offsetByCodePoints(at,1)
            val part=text.substring(at,end)
            fixed.add(Segment(part,part,"literal"))
            groups.addAll(part.map { it.toString() })
            at=end
        }
        refresh()
    }
    private var upperQuery=false
    private val uppercaseLookup get()=!literalInput && draft==null && searchPanel==null &&
        prefs.flag("reverse_code",false) && prefs.flag("reverse_upper",false) &&
        selection.any { it.scheme!=Scheme.English }
    private fun queryUpper(value:String):Boolean {
        if(!uppercaseLookup || value.isEmpty() || value.any { it !in 'A'..'Z' }) return false
        if(englishRun) commit()
        upperQuery=true
        shifted=false
        action("code:"+value.lowercase())
        return true
    }
    private var reloadJob:Job?=null
    private var privateField=false
    private val personal get() = searchPanel==null && !direct && !privateField && !prefs.flag("private",false)
    val haptics get() = prefs.flag("haptics")
    var upLevel=5
        private set
    var downLevel=5
        private set
    private var numbers=false
    private var screen:String?=null
    private val groups=mutableListOf<String>()
    private val cuts=mutableSetOf<Int>()
    private val joins=mutableSetOf<Join>()
    private var cloudJob:Job?=null
    private var rankJob:Job?=null
    private var lastRankAt=-1000L
    private var blockedRank=-1L
    private fun freezeRank(){
        blockedRank=serial
        rankJob?.cancel()
    }
    private val portableTap=ThemeMedia.Tap()
    private var media:ThemeMedia?=null
    private var mediaMask=0
    private var mediaOpacity=0
    private var offlinePanel:PolarPanel?=null
    private var mediaFeedback:MediaFeedback?=null
    private var panelTools=emptyList<String>()
    fun stamp(canvas:android.graphics.Canvas,w:Int,h:Int){
        if(mediaMask and 8==0 || !personal)return
        val edge=minOf(w,h)*.19f
        media?.mark(canvas,w-edge*.45f,edge*.45f,edge,mediaOpacity)
    }
    private val effects=KeyEffects(this,{ painter.skin },{ if(::preview.isInitialized) preview.flightTarget() else null })
    private var motion:ThemeMotion?=null
    fun effect(source:View,launch:Boolean,action:String="") {
        if(!launch && personal){
            mediaFeedback?.dispatch(InterfaceState.owner(ime),{ portableTap.play(it) }){
                if(android.os.Build.VERSION.SDK_INT>=26)offlinePanel?.beat()
            }
        }
        val spec=motion ?: return
        if(!personal || spec.fly!=launch)return
        // Only the private native painter sees a static letter label. No theme callback.
        val glyph=if(action.length==1 && action[0] in 'a'..'z')action else "✦"
        effects.emit(source,spec,glyph)
    }
    fun symbolWheel(source:View,x:Float,y:Float,key:Key,direction:Int = -1):Orbit? {
        if(simple || !ThemeParts.wheel(ime) || !prefs.flag("symbol_wheel")) return null
        val items=keyWheel(key,hint(key.up),hint(key.down),shifted,::hint)
        if(items.size !in 2..16 || (direction>=0 && items.size<4)) return null
        val toneIndex=items.indexOfFirst { it.tones.isNotEmpty() }
        val tones=items.getOrNull(toneIndex)?.tones.orEmpty()
        val hints=items.map {
            when {
                it.tones.isNotEmpty() -> it.label+"\n向外滑"
                it.action!=null && it.action.length>1 -> Bindings.name(it.action,titles)
                it.label.first().isDigit() -> "数字 "+it.label
                it.action!=null && it.label.first().isLetter() -> it.label
                it.label.length>1 && it.label!="……" -> it.label
                else -> symbolHint(it.label)
            }
        }
        val menu=Orbit(source,items.map { it.label },prefs,hints,wheelAngles(items.size),toneIndex,tones) { i ->
            if(i>=items.size) literal(tones[i-items.size].toString())
            else {
                val item=items[i]
                if(item.label.length==1 && item.label[0].lowercaseChar() in 'a'..'z' && (item.action==null || item.action.length==1))
                    directEnglish(item.label)
                else if(item.action!=null) gestureAction(item.action,direction==2 && i==2) else literal(item.label)
            }
        }
        return menu.takeIf { it.open(x,y,direction) }
    }
    private var pure=false
    private var live:RimeSession?=null
    private var draft:CodeDraft?=null
    private var englishRun=false
    private val nativeInput get()=pure && !direct && !englishRun

    // One command at a time. A cancelled editor's responses can never be
    // committed into another field. Keep deferred keys in arrival order.
    private fun nativeSend(command:Int,mask:Int=0,unhandled:()->Unit={}) {
        if(waiting) {
            deferredInput.add { nativeSend(command,mask,unhandled) }
            return
        }
        if(::preview.isInitialized)preview.rolling=-1
        val ticket=++serial
        val incognito=!personal
        waiting=true
        lookupJob=ime.serviceScope.launch {
            try {
                reloadJob?.join()
                val mode=selection.single()
                val previous=live
                val initial=prefs.string("rime_options/"+mode.key)+(if(latin) " +ascii_mode" else " -ascii_mode")
                val (session,result)=withContext(Dispatchers.IO) {
                    val session=previous ?: files.native(mode).let { RimeSession(it.first,it.second,
                        (if(!incognito && files.trustedLua(mode))"@trusted_lua " else " ")+initial) }
                    session to session.send(command,incognito,mask)
                }
                if(ticket!=serial) return@launch
                waiting=false
                live=session
                if(result.committed.isNotEmpty() && ime.commitText(result.committed))nextAfter(result.committed)
                pending=result.input
                choices=result.preview
                focus=if(composing) 0 else -1
                page=result.page
                preview.nativeFrame=result.takeIf { composing }
                preview.canForget=personal
                if(latin!=result.ascii) {
                    latin=result.ascii
                    prefs.set("latin_direct",latin)
                    typing=typing.forLanguage(latin)
                    prefs.typingMode=typing
                    nextDoubleClose=false
                    nextSingleClose=false
                    shifted=false
                    keys.forEach { it.invalidate() }
                }
                if(!result.handled) unhandled()
                if(command==RimeSession.COMMIT && composing) {
                    deferredInput.clear()
                    Toast.makeText(ime,"请先完成选词或取消编码",Toast.LENGTH_SHORT).show()
                }
                render()
            } catch(e:CancellationException) { throw e }
              catch(_:Exception) {
                if(ticket!=serial) return@launch
                waiting=false
                live=null
                preview.nativeFrame=null
                pending=""
                choices=null
                deferredInput.clear()
                render()
                Toast.makeText(ime,"Rime 加载失败，请刷新或重新选择方案",Toast.LENGTH_SHORT).show()
            } finally {
                if(ticket==serial) {
                    waiting=false
                    deferredInput.resumeNative { waiting }
                }
            }
        }
    }

    private fun afterNativeCommit(task:()->Unit) {
        if(!composing) task()
        else {
            nativeSend(RimeSession.COMMIT)
            deferredInput.addFirst(task)
        }
    }

    // Android still owns system shortcuts and Back. Only route physical keys
    // while our input view is visible, and never retain an event across fields.
    private val pressed=mutableMapOf<Pair<Int,Int>,Int>()
    fun hardware(event:KeyEvent):Boolean {
        if(!nativeInput || event.deviceId<0) return false
        val key=event.keyCode
        val released=event.action==KeyEvent.ACTION_UP
        // Meta can be pressed after a handled DOWN. Only intercept the matching
        // UP in that case, leaving new system shortcuts to Android.
        val physical=event.deviceId to key
        if(!released && (event.isMetaPressed || !prefs.flag("native_hardware",false))) return false
        val code=if(released) pressed.remove(physical) ?: return false else when(key) {
            KeyEvent.KEYCODE_DEL -> 0xff08
            KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER -> 0xff0d
            KeyEvent.KEYCODE_TAB -> 0xff09
            KeyEvent.KEYCODE_ESCAPE -> 0xff1b
            KeyEvent.KEYCODE_FORWARD_DEL -> 0xffff
            KeyEvent.KEYCODE_MOVE_HOME -> 0xff50
            KeyEvent.KEYCODE_MOVE_END -> 0xff57
            KeyEvent.KEYCODE_DPAD_LEFT -> 0xff51
            KeyEvent.KEYCODE_DPAD_UP -> 0xff52
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0xff53
            KeyEvent.KEYCODE_DPAD_DOWN -> 0xff54
            KeyEvent.KEYCODE_PAGE_UP -> 0xff55
            KeyEvent.KEYCODE_PAGE_DOWN -> 0xff56
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 0xffbe+key-KeyEvent.KEYCODE_F1
            else -> event.getUnicodeChar(event.metaState and (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON))
                .takeIf { it in 32..126 } ?: return false
        }
        val mask=(if(event.isShiftPressed) 1 else 0) or (if(event.isCtrlPressed) 4 else 0) or
            (if(event.isAltPressed) 8 else 0)
        if(released) nativeSend(code,mask or RimeSession.RELEASE)
        else {
            pressed[physical]=code
            val down=KeyEvent(event)
            nativeSend(code,mask) {
                ime.currentInputConnection?.let { ic ->
                    ic.sendKeyEvent(down)
                    ic.sendKeyEvent(KeyEvent.changeAction(down,KeyEvent.ACTION_UP))
                }
            }
        }
        return true
    }

    private fun nativeAction(key:String):Boolean {
        val ch=punctuation(key,false).singleOrNull()
        when {
            key.startsWith("rime:") -> rimeBinding(key)?.let { (code,mask) ->
                nativeSend(code,mask)
                nativeSend(code,mask or RimeSession.RELEASE)
            }
            key=="language" -> afterNativeCommit { nativeSend(RimeSession.LANGUAGE) }
            key=="⇧" -> return false
            latin && !composing -> return false
            key.length==1 && key[0] in 'a'..'z' -> {
                nativeSend(key[0].code) { afterNativeCommit { ime.commitText(key) } }
            }
            key.startsWith("letters:") -> showGroup(key.drop(8),true)
            key.startsWith("code:") -> key.drop(5).forEach { c ->
                nativeSend(c.code) { afterNativeCommit { ime.commitText(c.toString()) } }
            }
            key.startsWith("pick:") -> key.drop(5).toIntOrNull()?.let { menuWords().getOrNull(it-1)?.let(::pick) }
            key=="nextPage" -> nativeSend(RimeSession.NEXT)
            key=="prevPage" -> nativeSend(RimeSession.PREVIOUS)
            key=="分词" -> nativeSend(39)
            key=="锁定" -> if(composing) nativeSend(32) else return true
            ch!=null && ch in ' '..'~' && (ch.isLetterOrDigit() || ch==' ' || prefs.flag("native_punct",false)) ->
                nativeSend(ch.code) { afterNativeCommit { insertKey(key) } }
            !composing -> return false
            key in rimeKeys -> nativeSend(rimeKeys.getValue(key)) {
                if(key=="Esc") nativeSend(RimeSession.CANCEL)
                else afterNativeCommit { action(key) }
            }
            key in listOf("123","ABC","qwerty","t9") -> return false
            else -> afterNativeCommit { action(key) }
        }
        return true
    }

    private var pending=""
    private val fixed=mutableListOf<Segment>()
    private val composing get() = pending.isNotEmpty() || fixed.isNotEmpty() || nativeInput && choices!=null
    private var choices:Choices?=null
    private var original=emptyList<Segment>()
    private var lookupJob:Job?=null
    private var panel=false
    private var searchPanel:ClipboardPanel?=null
    private var normalHeight=0
    fun searchInput(value:String):Boolean {
        val target=searchPanel ?: return false
        target.type(value)
        return true
    }
    private fun resetPanelHeight() {
        if(normalHeight>0 && rows.layoutParams.height!=normalHeight) rows.layoutParams=LayoutParams(-1,normalHeight)
    }
    private fun leaveSearch() {
        if(searchPanel==null) return
        closeFloat()
        searchPanel=null
        ime.currentInputEditorInfo?.let { start(it) }
    }
    private val expireTip=Runnable { if(isAttachedToWindow && header.childCount>0 && !composing && !panel) render() }

    private var group=false
    private var highlighted:View?=null
    private val deferredInput=DeferredInput()
    private var waiting=false
    // Avoid a raw-code flash on the first key. Only show an interim frame
    // if startup is slow and there is no previous composition to keep.
    private var fallbackScheduled=false
    private val showSlowInput=Runnable {
        fallbackScheduled=false
        if(waiting && composing && !preview.hasSnapshot) render()
    }
    private fun cancelFallback() {
        removeCallbacks(showSlowInput)
        fallbackScheduled=false
    }
    private var page=0
    private var serial=0L
    private var fusionSession=System.nanoTime()
    private data class Review(val ticket:Long,val schemes:List<Mode>,val fixed:List<Segment>,
                              val frame:NextTransformer.Frame)
    private var review:Review?=null
    private var elapsed=0L
    private var prior=emptyList<Segment>()
    private var previous=0L
    private var edits=0
    private lateinit var preview:CompositionView
    private val header=FrameLayout(ime)
    var shifted=false
        private set

    init {
        orientation=VERTICAL
        layoutDirection=LAYOUT_DIRECTION_LTR
        isClickable=true
        setPadding(dp(4),dp(prefs.number("keyboard_top",2)),dp(4),dp(prefs.number("keyboard_bottom",3)))
        addView(header, LayoutParams(-1,-2))
        addView(rows,LayoutParams(-1,dp(236)))
    }

    fun start(info:EditorInfo) {
        review=null
        finish()
        history.reset(info.initialSelStart,info.initialSelEnd)
        setPadding(dp(4),dp(prefs.number("keyboard_top",2)),dp(4),dp(prefs.number("keyboard_bottom",3)))
        pure=prefs.pure
        direct=!supports(info)
        latin=!direct && prefs.flag("latin_direct",false)
        // Browsers also tag search bars as URI. Permit conversion without learning their contents.
        privateField=!permitsHistory(info)
        numbers=info.inputType and InputType.TYPE_MASK_CLASS in listOf(
            InputType.TYPE_CLASS_PHONE,InputType.TYPE_CLASS_NUMBER,InputType.TYPE_CLASS_DATETIME)
        val modes=files.modes()
        selection=prefs.chosen(modes)
        titles=modes.associate { it.key to it.label }
        simple=prefs.flag("minimal_keyboard",false)
        layout=DefaultPages.resolve(ResourcePacks.defaults(ime).pages,prefs.string("key_layout"),simple,prefs.flag("minimal_nine",false))
        fun selected(part:String)=ResourcePacks.active(ime,part)
        portableTap.close()
        mediaMask=0
        offlinePanel=null;mediaFeedback=null
        panelTools=emptyList()
        val owner=if(personal)selected("owner") else null
        media=owner?.media
        if(owner!=null)owner.media?.let { pack ->
            val prefs=PackAccess.store(ime)
            mediaMask=prefs.getInt(owner.title+"/media",0) and pack.approved
            val hash=if(pack.panel())PolarPanel.fingerprint(pack.bytes(0)) else null
            if(hash!=null && (!prefs.getBoolean(owner.title+"/panel",false) || prefs.getString(owner.title+"/panelHash","")!=hash))mediaMask=mediaMask and 1.inv()
            val panel=hash!=null && mediaMask and 1!=0 && android.os.Build.VERSION.SDK_INT>=26
            if(panel)panelTools=PolarPanel.toolbar(pack)
            if(panel || mediaMask and 16!=0)mediaFeedback=MediaFeedback(
                owner.title,mediaMask,if(panel)hash else null,pack.volume,
                prefs::getInt,{prefs.getBoolean(it,false)},{prefs.getString(it,null)})
            mediaOpacity=prefs.getInt(owner.title+"/opacity",pack.opacity)
            portableTap.open(ime,pack,mediaMask,prefs.getInt(owner.title+"/volume",pack.volume))
        }
        motion=if(personal)selected("效果")?.motion(ime) else null
        applyPackPages(prefs.flag("minimal_nine",false))
        painter=KeyPainter(ime,simple,selected("键帽")?.caps,selected("图案")?.pattern,
            if(privateField || prefs.flag("private",false))null else selected("H5键面")?.keyHtml)
        keyMotion=KeyMotion.create(ime,prefs,simple,painter.skin.dark)
        packWall=if(privateField) null else selected("背景")?.wall
        canAnimate=!simple && supports(info)&&!prefs.flag("private",false)
        typing=if(direct) TypingMode() else prefs.typingMode
        nextDoubleClose=false
        nextSingleClose=false
        lastDecodeMs=0
        upLevel=prefs.number("swipe_up",5)
        downLevel=prefs.number("swipe_down",5)
        updateBackground()
        rows.layoutParams=LayoutParams(-1,minOf(dp(prefs.number("height",236)),(resources.displayMetrics.heightPixels*.48f).toInt()))
        normalHeight=rows.layoutParams.height
        preview=CompositionView(ime,prefs,true,simple=simple).apply {
            visibility=GONE
            reshape=::reshapeCode
            tune=::tuneWord
            onNativePage={ next ->
                if(nativeInput && !waiting) nativeSend(if(next) RimeSession.NEXT else RimeSession.PREVIOUS)
            }
            onEditCode=::beginCodeEdit
            onCaret={ n -> if(nativeInput && !waiting) nativeSend(RimeSession.CARET+n) }
        }
        header.removeAllViews()
        header.layoutParams=LayoutParams(-1,preview.reservedHeight)
        header.addView(preview,FrameLayout.LayoutParams(-1,-1))
        header.addView(strip,FrameLayout.LayoutParams(-1,minOf(dp(52),preview.reservedHeight),Gravity.CENTER_VERTICAL))
        buildRows()
        refresh()
        if (!pure && !direct && selection.any { it.scheme!=null }) ime.serviceScope.launch {
            try { files.prepare() } catch (_:Exception) { /* Retried on first input. */ }
        }
    }

    private var packWall:PackWall?=null
    private fun updateBackground() {
        if(canAnimate){
            scene.begin(prefs,layout,ime.serviceScope,packWall)
            scene.post {
                if(canAnimate && scene.width>0 && scene.height>0){
                    val ratio=(1000f*scene.width/scene.height).toInt()
                    if(prefs.number("last_wall_aspect",0)!=ratio)prefs.set("last_wall_aspect",ratio)
                }
            }
        }
        else if(simple) scene.setBackgroundColor(painter.skin.base)
        else scene.background=painter.skin.backdrop()
    }

    private var typingSession=Any()
    private val history=EditorHistory()
    private var predictionCache=PredictionCache()
    fun resetEditor(){
        typingSession=Any()
        fusionSession=System.nanoTime()
        predictionEpoch++
        history.reset()
        predictionCache=PredictionCache()
        forgetNext()
        rankJob?.cancel()
        cloudJob?.cancel()
        ime.serviceScope.launch(Dispatchers.Default){ OfflineLM.resetEditor() }
    }
    fun editorCommitted(value:String){
        if(personal && ime.currentInputEditorInfo?.let{permitsHistory(it)}==true)
            history.committed(value,remember=prefs.localLang)
        else history.reset()
    }
    private suspend fun editorPrefix(connection:android.view.inputmethod.InputConnection):String {
        val local=prefs.localLang
        val session=typingSession
        if(local){
            val info=ime.currentInputEditorInfo ?: return ""
            if(!personal || !permitsHistory(info))return ""
            if(info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS!=0)return history.snapshot(null)
        }
        val before=withContext(Dispatchers.IO){
            try { connection.getTextBeforeCursor(2*EditorHistory.LIMIT,0)?.toString() }
            catch(_:Exception){null}
        }
        if(session!==typingSession || connection!==ime.currentInputConnection)return ""
        return if(local)history.localSnapshot(before) else before?.let{EditorHistory.tail(it)}.orEmpty()
    }
    fun finish() {
        resetEditor()
        review=null
        offlinePanel=null;mediaFeedback=null;portableTap.close();media=null;mediaMask=0
        scene.end()
        canAnimate=false
        upperQuery=false
        reverseJob?.cancel();reverseRequest=null
        closeFloat()
        previousOutput=""
        undoPolish=null
        removeCallbacks(expireTip)
        searchPanel=null
        draft=null
        englishRun=false
        removeBackCallback?.invoke()
        removeBackCallback=null
        live=null
        screen=null
        pressed.clear()
        effects.clear()
        reloadJob?.cancel()
        reloadJob=null
        removeCallbacks(flushUsage)
        flushUsage.run()
        cancelFallback()
        resolvingGlide=false
        glideMatches=emptyList()
        waiting=false
        serial++
        lookupJob?.cancel()
        rankJob?.cancel()
        cloudJob?.cancel()
        deferredInput.clear()
        keys.forEach { it.cancel() }
        groups.clear()
        cuts.clear()
        joins.clear()
        pending=""
        fixed.clear()
        original=emptyList()
        choices=null
        shifted=false
        group=false
        highlighted=null
        elapsed=0
        prior=emptyList()
        previous=0
        edits=0
        panel=false
        editing=false
        dismissNumber()
        rows.removeAllViews()
        if(::preview.isInitialized) preview.hideBubble()
        header.removeAllViews()
        strip.removeAllViews()
    }

    private fun reset() {
        if(nativeInput) {
            deferredInput.clear()
            nativeSend(RimeSession.CANCEL)
            return
        }
        prior=emptyList()
        groups.clear()
        cuts.clear()
        joins.clear()
        pending=""
        fixed.clear()
        original=emptyList()
        group=false
        shifted=false
        deferredInput.clear()
        refresh()
    }

    override fun onDetachedFromWindow() {
        review=null
        finish()
        super.onDetachedFromWindow()
    }

    var keyMotion:KeyMotion?=null
        private set
    var painter=KeyPainter(ime)
        private set
    var simple=false
        private set
    private var layout=CustomLayout.default
    private var titles=emptyMap<String,String>()
    private val wubiOnly get()=selection.singleOrNull()?.scheme==Scheme.Wubi
    private var neighbours=emptyMap<Char,String>()
    private var resolvingGlide=false
    private var glideMatches=emptyList<Segment>()
    var glideEnabled=false
        private set

    private fun spell(code:String) {
        if(draft!=null) { code.forEach { draftKey(it.toString()) };return }
        if(waiting || deferredInput.isNotEmpty()) { deferredInput.add { spell(code) };return }
        if(code.any { Bindings.blocked(it,wubiOnly,literalInput) }) return
        val upper=shifted
        shifted=false
        if(upper && !uppercaseLookup || literalInput) {
            directEnglish(if(upper) code.replaceFirstChar { it.uppercase() } else code)
            return
        }
        if(englishRun)commit()
        if(!nativeInput && !roomFor(code.length))return
        if(nativeInput && composing) { afterNativeCommit { shifted=upper;spell(code) };return }
        if(upper) upperQuery=true
        if(nativeInput) { action("code:"+code);return }
        val from=groups.size
        groups.addAll(code.map { it.toString() })
        pending+=code
        joins.add(Join(from,groups.size))
        refresh()
    }

    private fun glide(trace:List<TraceKey>) {
        if(draft!=null) return
        if(waiting || deferredInput.isNotEmpty()) { deferredInput.add { glide(trace) }; return }
        if(trace.size !in 2..48) return
        val upper=shifted
        val english=latin || upper && !uppercaseLookup
        if(!nativeInput && composing) commit()
        if(upper && uppercaseLookup) { upperQuery=true;shifted=false }
        val mask=when {
            nativeInput -> 0
            english -> Scheme.English.bit
            upperQuery -> selection.filterNot { it.scheme==Scheme.English }.sumOf { it.scheme?.bit ?: 0 }
            else -> selection.sumOf { it.scheme?.bit ?: 0 }
        }
        if(::preview.isInitialized)preview.rolling=-1
        val ticket=++serial
        waiting=true
        resolvingGlide=true
        lookupJob=ime.serviceScope.launch {
            val codes=withContext(Dispatchers.Default) { glideSpellings(trace) }
            val matches=try {
                if(mask==0) emptyList() else {
                    files.prepare()
                    withContext(Dispatchers.IO) { FuxiEngine.alternatives(codes,mask,prefs.number("english_case",4)) }
                }
            } catch(e:CancellationException) { throw e } catch(_:Exception) { emptyList() }
            if(ticket!=serial) return@launch
            resolvingGlide=false
            waiting=false
            val queued=deferredInput.takeBatch()
            if(nativeInput) action("code:"+codes.first())
            else if(english) {
                val text=matches.firstOrNull()?.text ?: codes.first()
                directEnglish(if(upper) text.replaceFirstChar { it.uppercase() } else text)
            } else {
                glideMatches=matches
                action("code:"+(matches.firstOrNull()?.code ?: codes.first()))
            }
            queued.forEach { it() }
        }
    }

    private var numberMenu:Orbit?=null
    private fun dismissNumber() {
        numberMenu?.close()
        numberMenu=null
    }
    fun expandDigit(source:View,x:Float,y:Float,digit:Int):Orbit? {
        dismissNumber()
        if(simple || !ThemeParts.wheel(ime) || !prefs.flag("symbol_wheel"))return null
        val forms=numberForms(digit)
        val shell=Orbit(source,forms.keys.toList(),prefs,numbers=forms.values.toList(),digit=digit) {
            if(spaceOnly)stageLiteral(forms.values.flatten()[it]) else ime.commitText(forms.values.flatten()[it])
        }
        numberMenu=shell.takeIf { it.open(x,y) }
        return numberMenu
    }
    private fun buildRows() {
        resetPanelHeight()
        syncBack()
        dismissNumber()
        keys.forEach { it.cancel() }
        rows.removeAllViews()
        keys.clear()
        val tab=when { editing -> KeyboardPage.Edit; numbers -> KeyboardPage.Numbers; else -> KeyboardPage.Letters }
        val page=layout.screens[screen] ?: layout[tab]
        val kind=page.usageKind(tab)
        painter.polar=false
        val grid=KeyboardGrid(ime,page)
        val panelTarget=when {
            screen!=null || editing || searchPanel!=null -> ""
            numbers -> "numbers"
            !simple -> "full"
            prefs.flag("minimal_nine",false) -> "minimal9"
            else -> "minimal26"
        }
        painter.panel(page,panelTarget)?.let {
            grid.background=android.graphics.drawable.BitmapDrawable(resources,it).apply { gravity=Gravity.FILL }
        }
        neighbours=emptyMap()
        val letters=tab==KeyboardPage.Letters && screen==null && !privateField && !direct
        val spelling=!simple && letters && prefs.flag("drag_spell",false) && searchPanel==null
        if(spelling) grid.spelling(prefs,::spell)
        glideEnabled=!simple && letters && !spelling && prefs.flag("glide_input",false)
        if(glideEnabled) {
            grid.startDistance=prefs.number("glide_distance",135)
            grid.glide=::glide
            grid.trailColor(painter.skin.accent)
        }
        if(!simple && letters && !spelling && prefs.flag("draw_gestures") && searchPanel==null && !prefs.flag("private",false)) {
            grid.trailColor(painter.skin.accent)
            grid.minSize=prefs.number("draw_size",66).coerceIn(42,120)
            grid.canDraw={ !composing && !waiting && searchPanel==null && draft==null }
            grid.draw={ shape ->
                val key=prefs.string(shape.pref,shape.default)
                if(key.isEmpty() || key !in DrawGesture.actions || composing || waiting || searchPanel!=null) false
                else {
                    if(haptics) keyFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    action(key)
                    true
                }
            }
        }
        if(letters && !nativeInput && prefs.flag("adjacent_keys",true)) grid.onNeighbours={ neighbours=it }
        for((r,row) in page.rows.withIndex()) for((c,key) in row.keys.withIndex()) {
            val bound=when {
                simple -> key
                key.main=="123" && key.down.isEmpty() && key.wheel.isEmpty() -> key.copy(down="Unicode")
                key.main=="，" && key.wheel.isEmpty() && (key.down=="," || key.up=="1" && key.down=="。") -> key.copy(down="language")
                key.main=="。" && key.wheel.isEmpty() && key.up=="0" && key.down=="?" -> key.copy(down=".")
                key.down.isNotEmpty() || key.wheel.isNotEmpty() -> key
                key.main=="⇧" && key.up=="Redo" -> key.copy(down="Voice")
                key.main=="⌫" && key.up=="Esc" -> key.copy(down="Polish")
                else -> key
            }
            val view=FuxiKeyView(this,bound,KeyUsage(kind,Position(r,c).slotId()),tab==KeyboardPage.Numbers)
            keys.add(view)
            grid.addView(view)
        }
        val kit=media
        if(kit==null || !personal || mediaMask and 7==0)rows.addView(grid,LayoutParams(-1,-1))
        else{
            val frame=FrameLayout(ime)
            if(kit.panel() && mediaMask and 1!=0 && panelTarget.isNotEmpty() && grid.background==null && android.os.Build.VERSION.SDK_INT>=26){
                val target=painter
                frame.addView(PolarPanel(ime,kit,grid){ ready,_ ->
                    if(grid.parent===frame && target===painter){
                        val wasReady=target.polar
                        target.polar=ready && personal
                        if(wasReady!=target.polar && panelTools.isNotEmpty())grid.post {
                            if(grid.isAttachedToWindow && target===painter && !composing)render()
                        }
                        for(i in 0 until grid.childCount)grid.getChildAt(i).invalidate()
                    }
                }.also { offlinePanel=it },-1,-1)
            }else kit.layer(ime,0,mediaMask,mediaOpacity)?.let { frame.addView(it,-1,-1) }
            frame.addView(grid,-1,-1)
            for(i in 1..2)kit.layer(ime,i,mediaMask,mediaOpacity)?.let { frame.addView(it,-1,-1) }
            rows.addView(frame,LayoutParams(-1,-1))
        }
    }

    fun hint(action:String):String {
        val face=Bindings.face(action,titles)
        return if(action.length==1) typing.key(face,numbers && !editing) else face
    }
    fun label(key:String)=when(key) {
        " " -> if(direct) "ABC" else if(englishRun) "英语" else if(latin) "EN" else selection.caption()
        else -> if(key.length==1 && key[0].isLetter() && shifted) hint(key).uppercase() else hint(key)
    }

    private fun switchLanguage() {
        if(direct) {
            Toast.makeText(ime,"此输入框仅支持直接输入",Toast.LENGTH_SHORT).show()
            return
        }
        commit()
        latin=!latin
        prefs.set("latin_direct",latin)
        typing=typing.forLanguage(latin)
        prefs.typingMode=typing
        nextDoubleClose=false
        nextSingleClose=false
        shifted=false
        prior=emptyList()
        refresh()
        Toast.makeText(ime,if(latin) "英文 · Ab 123 ,.!?" else selection.caption()+" · 中文标点",Toast.LENGTH_SHORT).show()
    }

    private fun reloadSchemes() {
        if(reloadJob?.isActive==true) return
        if(direct) {
            Toast.makeText(ime,"此输入框使用直输，长按刷新可选方案",Toast.LENGTH_SHORT).show()
            return
        }
        val restoreScheme=latin
        reloadJob=ime.serviceScope.launch {
            try {
                val all=withContext(Dispatchers.IO) { files.modes() }
                pure=prefs.pure
                val selected=prefs.chosen(all)
                val failed=withContext(Dispatchers.IO) { files.reload(selected) }
                val available=selected.filterNot { it in failed }
                if(available.isNotEmpty()) {
                    live=null
                    selection=available
                    titles=all.associate { it.key to it.label }
                    prior=emptyList()
                    if(restoreScheme && latin) {
                        latin=false
                        prefs.set("latin_direct",false)
                        typing=typing.forLanguage(false)
                        prefs.typingMode=typing
                    }
                    keys.forEach { it.invalidate() }
                }
                val message=if(failed.isEmpty() && available.isNotEmpty()) "已刷新 · "+selection.caption()
                    else "加载失败 · "+failed.joinToString("、") { it.label }.ifEmpty { "请长按刷新键选择方案" }
                Toast.makeText(ime,message,Toast.LENGTH_SHORT).show()
            } catch(e:CancellationException) { throw e }
              catch(_:Exception) { Toast.makeText(ime,"刷新失败，请长按检查方案",Toast.LENGTH_SHORT).show() }
            finally {
                if(reloadJob==kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    reloadJob=null
                    if(!composing && !group) render()
                }
            }
        }
        render()
    }

    private fun switchMode(id:String) {
        review=null
        val mode=files.modes().firstOrNull { it.key==id }
        if(mode==null) {
            Toast.makeText(ime,"未找到方案，请在主题 → 编辑 → 本机布局编辑器中重新绑定",Toast.LENGTH_SHORT).show()
            return
        }
        if(latin) switchLanguage()
        reloadJob?.cancel()
        reloadJob=null
        live=null
        selection=listOf(mode)
        prefs.save(selection)
        screen=null
        editing=false
        prior=emptyList()
        numbers=false
        buildRows()
        refresh()
        Toast.makeText(ime,"已切换至 "+mode.label,Toast.LENGTH_SHORT).show()
    }

    private fun setWidth(symbols:Boolean) {
        if(direct) {
            Toast.makeText(ime,"此输入框使用半角直输",Toast.LENGTH_SHORT).show()
            return
        }
        typing=if(symbols) typing.togglePunctuation() else typing.toggleWidth()
        prefs.typingMode=typing
        nextDoubleClose=false
        nextSingleClose=false
        (rows.getChildAt(0) as? PalettePanel)?.refreshSymbols()
        val example=typing.text("Ab 123")+if(typing.chinese) "，。！？" else ",.!?"
        Toast.makeText(ime,example,Toast.LENGTH_SHORT).show()
        keys.forEach { it.invalidate() }
        if(!composing) render()
    }

    private fun refresh() {
        if(pending.isEmpty()) englishRun=false
        choices=null
        preview.nativeFrame=null
        focus=-1
        original=emptyList()
        keys.forEach { it.invalidate() }
        lookup(null)
    }

    private fun lookup(index:Int?) {
        val priorReview=review
        review=null
        if(composing){
            predictionEpoch++
            // The editor fallback still needs the recent commit, not its stale suggestions.
            forgetNext(keepContext=true)
        }
        if(::preview.isInitialized)preview.rolling=-1
        serial++
        resolvingGlide=false
        lookupJob?.cancel()
        rankJob?.cancel()
        cloudJob?.cancel()
        page=0
        val old=choices
        if(index!=null) {
            focus=index
            choices=old?.copy(words=emptyList())
        }
        waiting=composing && (index!=null || pending.isNotEmpty())
        if(!waiting) {
            cancelFallback()
            render()
            return
        }
        if(!preview.hasSnapshot && !fallbackScheduled) {
            fallbackScheduled=true
            postDelayed(showSlowInput,80L)
        }
        val started=SystemClock.elapsedRealtime()
        val ticket=serial
        val code=pending
        val prefix=fixed.toList()
        val prefixLength=prefix.sumOf { it.code.length }
        val allKeys=groups.toList()
        val options=allKeys.drop(prefixLength)
        val activeJoins=joins.filter { it.start>=prefixLength && it.end<=allKeys.size }
        val limits=cuts+activeJoins.flatMap { listOf(it.start,it.end) }
        val boundaries=limits.map { it-prefixLength }.filter { it>0 }.toSet()
        val nearby=if(index==null && boundaries.isEmpty() && activeJoins.isEmpty() &&
            options.all { it.length==1 }) neighbours else emptyMap()
        val glided=glideMatches
        glideMatches=emptyList()
        val english=englishRun
        val protectSingle=prefs.flag("traditional_single",true)
        val legacyModel=prefs.legacyRank
        var traditionalOnly=false
        val refine=personal && prefs.student && !prefs.localLang && files.predictor(prefs.string("next_model"))!=null && prefs.string("rank_mode")=="shared" &&
            prefs.flag("shared_paths",false) && !upperQuery && !english && index==null &&
            boundaries.isEmpty() && activeJoins.isEmpty() && glided.isEmpty() &&
            options.all { it.length==1 }
        val fusion=if(prefs.localLang && prefs.flag("lang_search",false) && prefs.student &&
            personal && !upperQuery && !english && index==null && !latin &&
            code.length in 2..MAX_SENTENCE_KEYS && code.all{it in 'a'..'z'} && selection.all{it.scheme!=null} &&
            boundaries.isEmpty() && activeJoins.isEmpty() && glided.isEmpty() && options.all{it.length==1} &&
            ime.currentInputEditorInfo?.let{permitsHistory(it)}==true)System.nanoTime() else 0L
        var completed:Review?=null
        val customRanking=personal
        var menuPriorities:Priorities?=null
        val learn=personal && prefs.flag("learn")
        lookupJob=ime.serviceScope.launch {
            reloadJob?.join()
            val selected=if(upperQuery) selection.filterNot { it.scheme==Scheme.English } else selection
            val encoders=selected.map { it.encoder(prefs.number("english_case",4)) }
            val result=try {
                withContext(Dispatchers.IO) {
                    val priorities=if(customRanking) profile.priorities() else Priorities(emptyMap())
                    menuPriorities=priorities
                    if(english) {
                        val learned=if(learn) profile.rows("SELECT word FROM words WHERE scheme='english' AND custom!=2 "+
                            "AND word LIKE ? AND length(word)>?+0 GROUP BY word ORDER BY sum(n) DESC LIMIT 24",
                            code+"%",code.length.toString()).map { it.first() } else emptyList()
                        return@withContext englishChoices(code,learned,englishDictionary.candidates(code),priorities)
                    }
                    var rankModel=legacyModel && !protectSingle
                    suspend fun decode(value:String,options:List<String>):Choices {
                        val raw=files.lookup(value,selected,prefs,options,if(value==code)fusion else 0L,rankModel)
                        val resolved=raw.sentence.joinToString("") { it.code }
                        val query=if(resolved.length==value.length) resolved else value
                        return priorities.apply(if(learn) profile.rank(encoders,query,raw) else raw)
                    }
                    suspend fun initialChoices():Choices=if(index!=null) old ?: Choices(emptyList(),emptyList()) else {
                        val blocks=splitRanges(code.length,boundaries).map { range ->
                            val typed=code.substring(range)
                            val found=decode(typed,options.drop(range.first).take(typed.length))
                            if(activeJoins.any { it.start==prefixLength+range.first && it.end==prefixLength+range.last+1 })
                                return@map found.joined(typed)
                            val rest=typed.drop(found.sentence.sumOf { it.code.length })
                            if(rest.isEmpty() || boundaries.isEmpty()) found
                            else found.copy(sentence=found.sentence+Segment(rest,rest,"raw"))
                        }
                        if(blocks.size==1) blocks.first()
                        else {
                            val earlier=blocks.dropLast(1).flatMap { it.sentence }
                            Choices(earlier+blocks.last().sentence,blocks.first().words,blocks.last().paths.map { earlier+it })
                        }
                    }
                    val first=initialChoices()
                    traditionalOnly=useTraditionalOnly(protectSingle,prefix,first.sentence)
                    // Only legacy BIN ranking is embedded in lookup. FuxiLang reuses the first pass.
                    val baseline=if(legacyModel && protectSingle && !traditionalOnly){
                        rankModel=true
                        if(index==null)initialChoices() else first
                    }else first
                    val base=if(!traditionalOnly && refine && code.length<=64){
                        val id=prefs.string("next_model","large")
                        val better=try {
                            kotlinx.coroutines.withTimeoutOrNull(45){
                                val job=kotlinx.coroutines.currentCoroutineContext()[Job]!!
                                val model=predictor(id)
                                val left=prefix.joinToString(""){it.text}.takeLast(10)
                                val previous=priorReview?.takeIf { it.ticket+1==ticket &&
                                    it.schemes==selected && it.fixed==prefix }?.frame
                                val frame=NextTransformer.Frame(code,left,model)
                                model.refine(baseline,code,left,previous,frame){job.isActive}.also {
                                    if(job.isActive && frame.branches.isNotEmpty())
                                        completed=Review(ticket,selected.toList(),prefix,frame)
                                }
                            }
                        } catch(e:CancellationException){throw e} catch(_:Exception){null}
                        if(better==null)completed=null
                        if(better==null || better===baseline)baseline else priorities.apply(better)
                    }else baseline
                    val parts=prefix+base.sentence
                    val at=index ?: parts.lastIndex
                    val target=parts[at]
                    val offset=parts.take(at).sumOf { it.code.length }
                    val allCode=prefix.joinToString("") { it.code }+code
                    val limit=if(at<prefix.size) offset+target.code.length
                        else limits.filter { it>offset }.minOrNull() ?: allCode.length
                    val onward=allCode.substring(offset,limit.coerceIn(offset,allCode.length))
                    val targetKeys=allKeys.drop(offset).take(target.code.length)
                    val menu=if(target.code.length==code.length && index==null) base.words else decode(target.code,targetKeys).words
                    val local=FuxiEngine.focusWords(parts,at,menu,rankModel,prefs.flag("gpu",false),targetKeys)
                    val expanded=if(index!=null && onward.length>target.code.length) {
                        val restKeys=allKeys.drop(offset).take(onward.length)
                        val longer=decode(onward,restKeys).words.filter {
                            it.scheme!="raw" && it.code.length>target.code.length && restKeys.accepts(it.code)
                        }.distinctBy { it.code.length to it.text }
                        val varied=longer.distinctBy { it.code.length }
                        (local.take(2)+varied.take(3)+local.drop(2)+longer).distinctBy { it.text to it.code }
                    } else if(at==parts.lastIndex && base.sentence.isNotEmpty()) base.menuWithPaths(local) else local
                    val exact=priorities.order(expanded)
                    val mask=selected.sumOf { it.scheme?.bit ?: 0 }
                    val fixes=if(nearby.isEmpty() || mask==0) emptyList() else
                        FuxiEngine.alternatives(nearSpellings(code,nearby),mask,prefs.number("english_case",4))
                    val pool=fixes.distinctBy { it.text }.filter { word ->
                        word.text!=base.text && exact.none { it.text==word.text } && glided.none { it.text==word.text }
                    }
                    val ranked=if(rankModel)FuxiEngine.rankCorrections(prefix,base,pool,prefs.flag("gpu",false)) else pool
                    val candidates=priorities.order(ranked).take(prefs.number("adjacent_limit",4).coerceIn(1,8))
                    val menuResult=base.withSuggestions(exact,priorities.order(glided).take(6)+candidates)
                    if(rankModel && customRanking && index==null && boundaries.isEmpty() && activeJoins.isEmpty())
                        FuxiEngine.personalize(code,menuResult,priorities) else menuResult
                }
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) {
                Toast.makeText(ime,"方案加载失败，可回车输入原码",Toast.LENGTH_SHORT).show()
                old ?: Choices(listOf(Segment(code,code,"raw")),emptyList())
            }
            if(ticket!=serial) return@launch
            if(refine && personal && pending==code && blockedRank!=ticket)review=completed
            lastDecodeMs=SystemClock.elapsedRealtime()-started
            cancelFallback()
            waiting=false
            if(index==null && options.any { it.length>1 }) {
                val resolved=result.sentence.joinToString("") { it.code }
                if(options.accepts(resolved)) pending=resolved+pending.drop(resolved.length)
            }
            choices=result
            focus=index ?: (prefix.size+result.sentence.size-1)
            original=result.words
            render()
            if(!traditionalOnly && prefs.localLang && prefs.flag("lang_search",false)){
                if(fusion!=0L)scheduleFusion(ticket,fusion,selected,menuPriorities ?: Priorities(emptyMap()))
            }else if(!traditionalOnly && !english && index==null && boundaries.isEmpty() && activeJoins.isEmpty()) scheduleCloud(ticket,selected,menuPriorities)
            val queued=deferredInput.takeBatch()
            queued.forEach { it() }
        }
    }

    private fun scheduleRank(ticket:Long,menu:RankedMenu){
        val mode=prefs.string("rank_mode")
        val shared=mode=="shared" && files.predictor(prefs.string("next_model"))!=null
        if((!shared && mode !in listOf("llm","auto")) || !personal || !prefs.student || latin || upperQuery)return
        val profiles=AiProfiles(ime)
        val grant=if(shared)"" else profiles.rankGrant ?: return
        val predictorRevision=ModelFiles.predictors.revision
        val id=prefs.string("next_model","large")
        if(!shared && profiles.url(profiles.rankSlot).isBlank())return
        val connection=ime.currentInputConnection ?: return
        val words=menu.eligible
        if(words.size<2)return
        val preceding=(fixed+menu.base.sentence.dropLast(1)).joinToString("") { it.text }.takeLast(10)
        val limit=prefs.number("rank_limit",48)
        val code=pending
        val schemes=selection
        fun current()=ticket==serial && blockedRank!=ticket && choices===menu.shown && pending==code &&
            personal && isShown && composing && !waiting && !group && draft==null && screen==null &&
            !latin && !upperQuery && !englishRun && !preview.touching && pressed.isEmpty() &&
            cloudMenuAvailable(page,preview.rolling,preview.browsing) && connection===ime.currentInputConnection &&
            selection==schemes && prefs.student && (if(shared)predictorRevision===ModelFiles.predictors.revision && prefs.string("next_model","large")==id else profiles.rankGrant==grant) &&
            prefs.string("rank_mode")==mode && prefs.number("rank_limit",48)==limit &&
            ime.currentInputEditorInfo?.let { permitsHistory(it) &&
                it.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS==0 }==true
        rankJob=ime.serviceScope.launch {
            kotlinx.coroutines.delay(if(shared)80L else maxOf(360L,lastRankAt+1000-SystemClock.elapsedRealtime()))
            if(!current())return@launch
            try {
                val prefix=withContext(Dispatchers.IO){
                    CandidateRank.context(connection.getTextBeforeCursor(256,0)?.toString().orEmpty())
                }
                if(!current())return@launch
                if(shared){
                    val ranked=kotlinx.coroutines.withTimeoutOrNull(350){
                        withContext(Dispatchers.Default){
                            val job=kotlinx.coroutines.currentCoroutineContext()[Job]!!
                            predictor(id).semantic(prefix+preceding,words){job.isActive}
                        }
                    }
                    if(current() && ranked!=null && ranked!=words){
                        choices=menu.rank(ranked)
                        render()
                    }
                    return@launch
                }
                if(!CandidateRank.enabled(mode,true,true,prefix.codePointCount(0,prefix.length),limit))return@launch
                lastRankAt=SystemClock.elapsedRealtime()
                val ranked=CandidateRank.resolve(words,prefix,::current){CloudService.rank(prefs,grant,prefix,words)}
                if(current())CloudService.rankStatus=grant to (ranked!=null)
                if(ranked==null)return@launch
                if(current() && ranked!=words){
                    choices=menu.rank(ranked)
                    render()
                }
            } catch(e:CancellationException){throw e}
              catch(_:Exception){ /* Keep the already visible local menu. */ }
        }
    }

    private fun scheduleFusion(ticket:Long,capture:Long,selected:List<Mode>,priorities:Priorities){
        val code=pending
        val initial=choices ?: return
        val modelId=prefs.string("lang_file")
        val model=files.language(modelId) ?: return
        val connection=ime.currentInputConnection ?: return
        val prefix=fixed.toList()
        val session=fusionSession
        val learn=prefs.flag("learn")
        val encoders=selected.map { it.encoder(prefs.number("english_case",4)) }
        fun current()=ticket==serial && session==fusionSession && blockedRank!=ticket && choices===initial &&
            pending==code && personal && isShown && composing && !waiting && !group && draft==null &&
            screen==null && !latin && !upperQuery && !englishRun && !preview.touching && pressed.isEmpty() &&
            cloudMenuAvailable(page,preview.rolling,preview.browsing) && connection===ime.currentInputConnection &&
            selected==selection && fixed==prefix && prefs.student && prefs.localLang && prefs.flag("lang_search",false) &&
            prefs.flag("learn")==learn && prefs.string("lang_file")==modelId &&
            ime.currentInputEditorInfo?.let{permitsHistory(it)}==true
        rankJob=ime.serviceScope.launch {
            kotlinx.coroutines.delay(65)
            if(!current())return@launch
            try {
                val context=editorPrefix(connection)
                val left=EditorHistory.tail(context+prefix.joinToString(""){it.text})
                if(!current() || !useLang(left))return@launch
                val learned=if(learn)withContext(profile.io){profile.searchPreferences(encoders,code)} else emptyArray()
                if(!current())return@launch
                val paths=withContext(Dispatchers.Default){
                    val job=kotlinx.coroutines.currentCoroutineContext()[Job]!!
                    OfflineLM.search(model,capture,code,left,learned,session){job.isActive}
                }
                if(paths.isEmpty() || !current())return@launch
                // Keep manual priorities above model scores. Rebuild the last
                // segment menu when the winning segmentation changes.
                val exact=paths.filter{it.isNotEmpty() && it.joinToString(""){seg->seg.code}==code}
                if(exact.isEmpty())return@launch
                val options=(exact+listOf(initial.sentence)+initial.paths).distinct()
                    .filter{it.isNotEmpty() && it.joinToString(""){s->s.code}==code && it.none{s->s.scheme=="raw"}}
                val winner=if(priorities.raised(initial.sentence.pathWord()) ||
                    initial.sentence.any{priorities.raised(it)})initial.sentence else exact.first()
                val last=winner.last()
                val menu=if(last.code==initial.sentence.lastOrNull()?.code)
                    initial.words.filterNot{it in initial.alternatives || it.scheme=="path"}
                else withContext(Dispatchers.IO){files.lookup(last.code,selected,prefs).words}
                val full=winner.pathWord()
                // Preserve segmentation alternatives for editing, but give each visible
                // whole sentence at most one slot. A suffix may have the same text as
                // a whole candidate and must still consume its own code span.
                val variants=options.map{it.pathWord()}.filter{it.text!=full.text}.distinctBy{it.text}
                val words=(listOf(last)+variants.take(2)+menu+variants.drop(2))
                    .filterNot{it.scheme=="path" && it.text==full.text}
                    .distinctBy{it.text to it.code}
                val updated=Choices(winner,emptyList(),options).withSuggestions(priorities.order(words),initial.alternatives.toList())
                if(editorPrefix(connection)!=context || !current())return@launch
                choices=updated
                focus=prefix.size+winner.lastIndex
                original=updated.words
                render()
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ /* The immediate dictionary result stays usable. */ }
        }
    }

    private fun scheduleCloud(ticket:Long,selected:List<Mode>,priorities:Priorities?) {
        val code=pending
        val offline=prefs.localLang
        fun fieldAllowed()=ime.currentInputEditorInfo?.let {
            permitsHistory(it) && (offline || it.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS==0)
        }==true
        val model=if(offline && prefs.student)files.language(prefs.string("lang_file")) else null
        val cloud=CloudProtocol.eligible(code,if(offline)model!=null else prefs.flag("cloud_on",false),personal,latin) && !prefs.pure && fieldAllowed()
        val localAllowed=model!=null && code.isNotEmpty() && code.length<=MAX_SENTENCE_KEYS && code.all{it in 'a'..'z'} && personal && !latin && !upperQuery && !prefs.pure && fieldAllowed()
        if(offline && !localAllowed)return
        if(!offline && !cloud && prefs.string("rank_mode","local")=="local")return
        val menu=RankedMenu(choices ?: return,priorities)
        if(!offline)scheduleRank(ticket,menu)
        if(!offline && !cloud)return
        val grant=if(offline)null else CloudService.ticket(prefs) ?: return
        val connection=ime.currentInputConnection ?: return
        // Scheme aliases, learned words, editor contents and the fixed prefix stay local.
        val base=menu.base
        fun current()=ticket==serial && blockedRank!=ticket && choices===menu.shown && pending==code &&
            cloudMenuAvailable(page,preview.rolling,preview.browsing) && !prefs.pure &&
            connection===ime.currentInputConnection && fieldAllowed() &&
            prefs.localLang==offline && (if(offline) personal && !latin && !upperQuery && prefs.student &&
                model==files.language(prefs.string("lang_file")) && !waiting && composing && isShown && screen==null &&
                selection==selected && pressed.isEmpty()
            else CloudProtocol.eligible(code,grant?.valid()==true,personal,latin))
        val types=selected.map { it.scheme?.label ?: "Rime" }.distinct()
        val fieldSession=fusionSession
        cloudJob=ime.serviceScope.launch {
            kotlinx.coroutines.delay(if(offline)100L else 600L)
            if(!current()) return@launch
            var originalPrefix:String?=null
            val extra=try {
                if(model!=null){
                    val prefix=editorPrefix(connection)
                    originalPrefix=prefix
                    if(!current())return@launch
                    val left=EditorHistory.tail(prefix+fixed.joinToString(""){it.text})
                    if(!useLang(left))return@launch
                    val schemes=selected.mapNotNull { it.scheme }.flatMap {
                        if(it==Scheme.Mixed)listOf(Scheme.Pinyin,Scheme.Wubi) else listOf(it)
                    }.filter{it!=Scheme.English}.distinct().map{it.name}
                    withContext(Dispatchers.Default){
                        val job=kotlinx.coroutines.currentCoroutineContext()[Job]!!
                        OfflineLM.generate(model,left,code,schemes,{c,key->files.reverse(c,Scheme.valueOf(key))}){job.isActive}
                            .map{Segment(it,code,"fuxilang")}
                    }
                }else CloudService.suggest(prefs,code,types,grant!!)
            } catch(e:CancellationException) { throw e } catch(_:Exception) { return@launch }
            if(extra.isEmpty() || fieldSession!=fusionSession) return@launch
            if(offline && editorPrefix(connection)!=originalPrefix)return@launch
            while(preview.touching && ticket==serial) kotlinx.coroutines.delay(60)
            if(!current()) return@launch
            val local=base.words.filterNot { it in base.alternatives }
            if(offline){
                val order=withContext(profile.io){profile.priorities()}
                if(preview.touching || !current())return@launch
                val lead=extra.take(3).map { g -> local.firstOrNull { it.text==g.text && it.code==code } ?: g }
                val merged=(lead+local.take(4)+extra.drop(3)+local.drop(4)).distinctBy { it.text to it.code }
                choices=menu.cloud(base.withSuggestions(order.order(merged),base.alternatives.toList()))
                render()
                return@launch
            }
            val unique=extra.filter { item -> item.text!=base.text && base.words.none { it.text==item.text } }
            if(unique.isEmpty()) return@launch
            val order=withContext(profile.io) { profile.priorities() }
            if(preview.touching || !current()) return@launch
            choices=menu.cloud(base.withSuggestions(order.order(local.take(2)+unique.take(1)+local.drop(2)+unique.drop(1)),base.alternatives.toList()))
            render()
        }
    }

    private fun reshapeCode(index:Int,split:Boolean,fraction:Float) {
        if(waiting || nativeInput || englishRun) return
        val parts=fixed+choices?.sentence.orEmpty()
        val update=Boundaries(cuts,joins).reshape(parts,fixed.size,index,split,fraction)
        if(update==null) {
            val hint=when {
                index<fixed.size -> "已锁定，退格解锁后再调整"
                split -> "单个编码无法再切分"
                else -> "没有可合并的相邻词"
            }
            Toast.makeText(ime,hint,Toast.LENGTH_SHORT).show()
            return
        }
        cuts.clear()
        cuts.addAll(update.cuts)
        joins.clear()
        joins.addAll(update.joins)
        refresh()
    }

    private fun tuneWord(word:Segment,action:WordAction) {
        if(action==WordAction.Pick) { pick(word); return }
        if(waiting) return
        val i=menuWords().indexOf(word)
        if(i<0) return
        if(nativeInput) {
            when {
                action==WordAction.Pin -> nativeSend(RimeSession.HIGHLIGHT+i)
                action==WordAction.Forget && personal -> nativeSend(RimeSession.DELETE+i) {
                    Toast.makeText(ime,"当前方案未删除此候选",Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if(!personal) {
            Toast.makeText(ime,"隐私输入时不保存候选偏好",Toast.LENGTH_SHORT).show()
            return
        }
        val ticket=serial
        val target=if(word.scheme=="whole") {
            choices?.sentence?.takeIf { it.isNotEmpty() }?.pathWord() ?: fixed.lastOrNull() ?: return
        } else word
        val refocus=focus.takeIf { it>=0 && it<fixed.size+choices?.sentence.orEmpty().lastIndex }
        ime.serviceScope.launch {
            try {
                withContext(profile.io) { profile.adjust(target,action) }
                if(PrivateSync(ime).autoWords) LiveSync.trigger(ime)
                if(ticket!=serial) return@launch
                val msg=if(action==WordAction.Forget) "已清除词频和偏好，内置词仍可出现" else "已"+action.title+"候选"
                Toast.makeText(ime,msg,Toast.LENGTH_SHORT).show()
                if(refocus!=null) lookup(refocus) else refresh()
            } catch(e:android.database.SQLException) {
                Toast.makeText(ime,"候选偏好保存失败",Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun edit(index:Int) {
        if(fixed.getOrNull(index)?.scheme=="literal")return
        if(englishRun) { beginCodeEdit(index); return }
        if(nativeInput) return
        if(index !in (fixed+choices?.sentence.orEmpty()).indices || waiting) return
        lookup(index)
    }

    private fun menuWords()=candidateWords(prefs.flag("candidate_single",false),fixed,choices)

    private fun pick(word:Segment) {
        review=null
        if(waiting) return
        val index=menuWords().indexOf(word)
        if(index<0) return
        if(nativeInput) {
            nativeSend(RimeSession.SELECT+index)
            return
        }
        if(englishRun) {
            choices=Choices(listOf(word),emptyList())
            commit()
            return
        }
        if(choices?.alternatives?.contains(word)==true) {
            pending=word.code
            choices=Choices(listOf(word),emptyList())
            commit()
            return
        }
        if(word.scheme=="whole") { commit(); return }
        if(word.scheme=="path") {
            val base=choices ?: return
            val path=base.paths.firstOrNull { it.pathWord()==word } ?: return
            if(word.code.length!=pending.length) return
            pending=word.code
            choices=base.copy(sentence=path,words=emptyList())
            lookup(fixed.size+path.lastIndex)
            return
        }
        if(word.scheme=="cloud" || word.scheme=="fuxilang") {
            if(word.code!=pending) return
            choices=Choices(listOf(word),emptyList())
            original=emptyList()
            commit()
            return
        }
        val parts=fixed+choices?.sentence.orEmpty()
        val raw=fixed.joinToString("") { it.code }+pending
        val offset=parts.take(focus.coerceAtLeast(0)).sumOf { it.code.length }
        val change=revise(parts,raw,focus,word,groups.drop(offset)) ?: return
        fixed.clear()
        fixed.addAll(change.confirmed)
        pending=change.pending
        if(change.keep.isNotEmpty()) {
            choices=Choices(change.keep,emptyList())
            lookup(fixed.size+change.keep.lastIndex)
            return
        }
        choices=null
        if(pending.isEmpty()) commit() else refresh()
    }

    private fun logOutput(value:String,source:String,parts:List<Segment> = emptyList()) {
        if(!personal || !prefs.flag("typing_log",false) || value.isEmpty()) return
        val decoded=parts.isNotEmpty()
        profile.log(TypingEntry(System.currentTimeMillis(),source,typing,selection.namespace(prefs),value,
            parts.joinToString("") { it.code },parts,if(decoded) original else emptyList(),
            elapsed,if(decoded) lastDecodeMs else 0,edits,decoded && groups.any { it.length>1 }))
    }

    private fun insertKey(key:String) {
        val value=when {
            typing.chinese && key=="\"" -> if(nextDoubleClose) "”" else "“"
            typing.chinese && key=="'" -> if(nextSingleClose) "’" else "‘"
            else -> typing.key(key,numbers && !editing)
        }
        if(spaceOnly && key!=" "){
            stageLiteral(value)
            if(key=="\"")nextDoubleClose=!nextDoubleClose
            if(key=="'")nextSingleClose=!nextSingleClose
            return
        }
        if(ime.commitText(value)) {
            if(key=="\"") nextDoubleClose=!nextDoubleClose
            if(key=="'") nextSingleClose=!nextSingleClose
            logOutput(value,if(latin) "latin" else "key")
            if(latin && value==" " && prefs.localLang && !prefs.pure && !nativeInput)nextAfter(value)
            elapsed=0
            edits=0
        }
    }

    private fun record(parts:List<Segment>) {
        if(personal) profile.record(prefs,Record(System.currentTimeMillis(),elapsed,selection.namespace(prefs),
            parts.joinToString("") { it.code },parts,original,edits,prior,prefs.number("english_case",4),englishRun))
        if(personal && prefs.flag("learn") && PrivateSync(ime).autoWords) LiveSync.trigger(ime)
        prior=if(personal && prefs.flag("learn") && parts.isNotEmpty())
            (prior+parts).takeLastWhile { it.canJoin() }.takeLast(3) else emptyList()
        previous=SystemClock.elapsedRealtime()
        elapsed=0
        edits=0
    }

    private fun commit(raw:Boolean=false,partial:Boolean=false,confirm:Boolean=false) {
        if (!composing) return
        if(nativeInput) { nativeSend(RimeSession.COMMIT); return }
        if (partial && !raw && !englishRun && custom && pending.isNotEmpty()) {
            val first=choices!!.sentence.first()
            if(choices!!.sentence.size==1 && first.code.length<pending.length) { lock(first,false); return }
        }
        val tail=when {
            pending.isEmpty() -> emptyList()
            englishRun && (raw || choices==null) -> listOf(Segment(pending,pending,"english"))
            raw -> listOf(Segment(pending,pending,"raw"))
            else -> choices?.sentence.orEmpty().let { parts ->
                val rest=pending.drop(parts.sumOf { it.code.length })
                if(rest.isEmpty())parts else parts+Segment(rest,rest,"raw")
            }
        }
        if(spaceOnly && !confirm){
            fixed.addAll(tail)
            pending=""
            refresh()
            return
        }
        val parts=fixed+tail
        val output=if(raw && !spaceOnly)parts.joinToString(""){it.code}
            else parts.joinToString("") { if(it.scheme=="literal" || englishRun || raw)it.text else typing.text(it.text) }
        if(ime.commitText(output)) {
            nextAfter(output)
            logOutput(output,if(raw) "raw" else "conversion",parts)
            if(!raw || englishRun) record(parts)
        }else return
        if(raw) { prior=emptyList(); elapsed=0; edits=0; previous=0 }
        fixed.clear()
        original=emptyList()
        groups.clear()
        cuts.clear()
        joins.clear()
        pending=""
        refresh()
    }

    private fun lock(part:Segment,finish:Boolean) {
        review=null
        if(part.code.isEmpty() || !pending.startsWith(part.code)) return
        fixed.add(part)
        pending=pending.drop(part.code.length)
        choices=null
        if(finish && pending.isEmpty()) commit() else refresh()
    }

    fun cursor(direction: Direction) {
        review=null
        forgetNext()
        if(searchPanel!=null) return
        if(draft!=null) { draftKey(direction.name); return }
        if (waiting || deferredInput.isNotEmpty()) {
            deferredInput.add { cursor(direction) }
            return
        }
        if(nativeInput && composing) {
            nativeSend(when(direction) {
                Direction.Left -> 0xff51
                Direction.Right -> 0xff53
                Direction.Up -> 0xff52
                Direction.Down -> 0xff54
            })
            return
        }
        // DPAD_DOWN on an empty editor can move focus into a different
        // field (e.g. a direct-input field). Keep the current IME session.
        if(direction==Direction.Down && !composing) {
            val ic=ime.currentInputConnection ?: return
            if(ic.getTextBeforeCursor(1,0).isNullOrEmpty() && ic.getTextAfterCursor(1,0).isNullOrEmpty()
                && ic.getSelectedText(0).isNullOrEmpty()) return
        }
        commit()
        prior=emptyList()
        ime.sendDownUpKeyEvents(when (direction) {
            Direction.Left -> KeyEvent.KEYCODE_DPAD_LEFT
            Direction.Right -> KeyEvent.KEYCODE_DPAD_RIGHT
            Direction.Up -> KeyEvent.KEYCODE_DPAD_UP
            Direction.Down -> KeyEvent.KEYCODE_DPAD_DOWN
        })
    }

    fun holdAction(value:String) {
        if(value.length==1 && value[0].lowercaseChar() in 'a'..'z')
            directEnglish(if(shifted) value.uppercase() else value)
        else action(value)
    }

    private val englishDictionary by lazy {
        BundledData.raw(ime,cn.fuxi.R.raw.fuxi_english).bufferedReader().useLines { lines ->
            val ranked=lines.map { it.substringBefore('\t') to (it.substringAfterLast('\t').toDoubleOrNull() ?: 0.0) }
                .sortedBy { it.second }.map { it.first }.toList()
            EnglishPrefixes(ranked)
        }
    }

    fun nineSwipe(value:String) {
        if(queryUpper(value)) return
        shifted=false
        if(value.singleOrNull()?.isDigit()==true) action(value)
        else action("code:"+value.lowercase())
    }

    fun englishSwipe(value:String) {
        if(queryUpper(value)) return
        if(draft!=null) { draftKey(value); return }
        if(direct) { directEnglish(value); return }
        if(resolvingGlide || deferredInput.isNotEmpty() || waiting && !englishRun) {
            deferredInput.add { englishSwipe(value) }
            return
        }
        if(nativeInput && composing) { afterNativeCommit { englishSwipe(value) }; return }
        if(!roomFor(value.length,value.codePointCount(0,value.length)))return
        if(!englishRun) {
            commit()
            prior=emptyList()
            englishRun=true
        }
        shifted=false
        groups.add(value)
        pending+=value
        refresh()
    }

    private fun beginCodeEdit(index:Int) {
        if(waiting || nativeInput || !composing) return
        if(fixed.any{it.scheme=="literal"}){toast("混合文本请用退格修改");return}
        val code=fixed.joinToString("") { it.code }+pending
        val parts=fixed+choices?.sentence.orEmpty()
        val caret=if(index in parts.indices) parts.take(index+1).sumOf { it.code.length } else code.length
        draft=CodeDraft(code,caret.coerceAtMost(code.length))
        rankJob?.cancel()
        cloudJob?.cancel()
        render()
    }

    private fun draftKey(key:String) {
        val old=draft ?: return
        draft=when {
            key=="Esc" -> null
            key=="Left" -> old.move(-1)
            key=="Right" -> old.move(1)
            key=="⌫" -> old.erase()
            key==" " || key=="↵" -> {
                draft=null
                if(old.value==fixed.joinToString("") { it.code }+pending) { render(); return }
                fixed.clear()
                joins.clear()
                cuts.clear()
                groups.clear()
                groups.addAll(old.value.map { it.toString() })
                pending=old.value
                edits++
                refresh()
                return
            }
            key.startsWith("letters:") -> { showGroup(key.drop(8),true); return }
            key=="⇧" -> { shifted=!shifted; keys.forEach { it.invalidate() }; old }
            else -> {
                val value=key.removePrefix("code:")
                if(value.length!=1 || value[0].lowercaseChar() !in 'a'..'z') return
                if(!englishRun && Bindings.blocked(value[0].lowercaseChar(),wubiOnly,false)) return
                old.insert(if(!englishRun) value.lowercase() else if(shifted) value.uppercase() else value)
            }
        }
        if(key!="⇧" && shifted) { shifted=false; keys.forEach { it.invalidate() } }
        render()
    }

    private fun drawDraft(code:CodeDraft) {
        preview.hideBubble()
        preview.visibility=GONE
        strip.visibility=VISIBLE
        strip.removeAllViews()
        fun control(label:String,action:String,name:String) {
            button(textButton(label,19f) { draftKey(action) }.apply { contentDescription=name },1f,action=="↵")
        }
        control("×","Esc","取消修改")
        control("‹","Left","左移")
        val before=code.value.take(code.caret)
        val after=code.value.drop(code.caret)
        val visible=(if(before.length>6) "…" else "")+before.takeLast(6)+"│"+after.take(6)+if(after.length>6) "…" else ""
        button(textButton(visible,16f) {}.apply {
            isClickable=false
            contentDescription=code.value
            isSingleLine=true
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this,9,16,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        },4f)
        control("›","Right","右移")
        control("✓","↵","重新转换")
    }

    // Uppercase reverse lookup takes precedence over direct uppercase insertion.
    fun directEnglish(value:String) {
        if(queryUpper(value)) return
        if(draft!=null) { draftKey(value); return }
        shifted=false
        keys.forEach { it.invalidate() }
        fun insert() {
            prior=emptyList()
            if(ime.commitText(value)){
                logOutput(value,"latin")
                if(prefs.localLang && !prefs.pure && !nativeInput)nextAfter(value)
            }
            elapsed=0
            edits=0
        }
        if(waiting || deferredInput.isNotEmpty()) deferredInput.add { directEnglish(value) }
        else if(nativeInput) afterNativeCommit { insert() }
        else if(spaceOnly)stageLiteral(value)
        else { commit(); insert() }
    }

    fun gestureAction(key:String,down:Boolean) {
        if(down && !composing && key in listOf("ABC","language")) return
        action(key)
    }

    private var toolJob:Job?=null
    private var undoPolish:PolishEdit?=null
    private var undoUntil=0L
    private fun toast(text:String)=Toast.makeText(ime,text,Toast.LENGTH_SHORT).show()
    private var previousOutput=""
    private var floating:android.widget.PopupWindow?=null
    private fun closeFloat() {
        spaceMic=null
        toolJob?.cancel()
        toolJob=null
        floating?.dismiss()
        floating=null
        syncBack()
    }

    // Separate IME subwindow, so opening tools never changes the editor's bottom inset.
    private fun showFloat(view:View,heightDp:Int):Boolean {
        closeFloat()
        if(!isAttachedToWindow) return false
        val pos=IntArray(2)
        getLocationOnScreen(pos)
        val gap=dp(if(view===searchPanel) 48 else 5)
        val h=minOf(dp(heightDp),pos[1]-gap-dp(28))
        if(h<dp(if(heightDp==228) 132 else 102)) { toast("键盘上方空间不足");return false }
        val frame=FrameLayout(ime).apply {
            background=GradientDrawable().apply {
                setColor(boardTone(0) or Color.BLACK)
                cornerRadius=dp(16).toFloat()
                setStroke(dp(1),boardTone(3))
            }
            clipToOutline=true
            setPadding(dp(4),dp(4),dp(4),dp(4))
            addView(view,FrameLayout.LayoutParams(-1,-1))
        }
        val win=android.widget.PopupWindow(frame,width-dp(10),h,false).apply {
            isClippingEnabled=false
            elevation=dp(6).toFloat()
            inputMethodMode=android.widget.PopupWindow.INPUT_METHOD_NOT_NEEDED
            animationStyle=0
        }
        try { win.showAsDropDown(this,dp(5),-height-h-gap,Gravity.START) }
        catch(_:android.view.WindowManager.BadTokenException) { return false }
        floating=win
        syncBack()
        if(prefs.flag("ai_motion")) {
            frame.translationY=dp(8).toFloat()
            frame.alpha=0f
            frame.animate().translationY(0f).alpha(1f).setDuration(150).start()
        }
        return true
    }
    private var spaceMic:VoiceInput?=null
    fun holdVoice():((Boolean)->Unit)? {
        if(!personal || composing || waiting || draft!=null) {
            toast(if(!personal) "当前输入框不允许语音输入" else "请先完成选词")
            return null
        }
        val recording=VoiceInput()
        startVoice(recording)
        return { accept ->
            if(spaceMic===recording) {
                spaceMic=null
                if(accept) recording.stopped=true else closeFloat()
            }
        }
    }
    private fun startVoice(held:VoiceInput?=null) {
        val tools=WritingTools(ime)
        val id=tools.provider
        if(ime.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("请先在伏羲设置 → AI 服务中授权麦克风");return
        }
        if(id==0 && !ime.hasOfflineSpeech()) { toast("请安装伏羲离线语音插件 1.1");return }
        val mic=held ?: VoiceInput()
        val box=LinearLayout(ime).apply { orientation=VERTICAL }
        val label=TextView(ime).apply {
            text=SpeechProtocol.names[id]+if(held==null) " · 正在录音" else if(id==0) " · 松开识别" else " · 松开发送识别"
            gravity=Gravity.CENTER
            setTextColor(boardTone(2));textSize=16f
            setPadding(dp(10),0,dp(10),0)
        }
        val wave=SignalView(ime)
        val controls=LinearLayout(ime)
        box.addView(android.widget.ScrollView(ime).apply { addView(label) },LayoutParams(-1,0,1f))
        box.addView(wave,LayoutParams(-1,dp(32)))
        box.addView(controls,LayoutParams(-1,dp(42)))
        fun button(title:String,run:()->Unit) {
            controls.addView(textButton(title,15f,run).apply {
                setTextColor(boardTone(2));background=tile(boardTone(3))
            },LayoutParams(0,-1,1f).apply {setMargins(dp(3),0,dp(3),0)})
        }
        fun cancel() { controls.removeAllViews();button("取消") { closeFloat() } }
        cancel()
        if(held==null) button(if(id==0) "结束识别" else "停止并发送") { mic.stopped=true;cancel() }
        if(!showFloat(box,156)) return
        spaceMic=held
        val connection=ime.currentInputConnection
        toolJob=ime.serviceScope.launch {
            try {
                val data=mic.record(wave)
                if(held!=null && !mic.stopped) {
                    label.text="已录满 120 秒 · 松开识别"
                    while(!mic.stopped) kotlinx.coroutines.delay(40)
                }
                if(id!=0 && !mic.stopped) {
                    label.text="已录满 120 秒，发送至 "+SpeechProtocol.names[id]+"？"
                    wave.visibility=GONE
                    val send=kotlinx.coroutines.CompletableDeferred<Unit>()
                    cancel()
                    button("发送识别") { send.complete(Unit) }
                    send.await()
                    wave.visibility=VISIBLE
                }
                cancel()
                label.text="识别中 · "+SpeechProtocol.names[id]
                wave.level=-1f
                val voice=withContext(Dispatchers.IO) {
                    if(id==0) ime.offlineSpeech(data) else tools.speech(id,data)
                }.take(16000)
                require(voice.isNotBlank()) { "没有识别到语音" }
                wave.visibility=GONE
                label.text=voice
                button("重录") { startVoice() }
                button("插入") {
                    if(connection===ime.currentInputConnection && personal && !composing && ime.commitText(voice)) closeFloat()
                    else toast("请先完成选词或检查输入框")
                }
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) {
                cancel()
                wave.visibility=GONE
                label.text=if(e is java.io.IOException) "识别失败，请检查插件或网络" else e.message ?: "识别失败"
                button("重录") { startVoice() }
            }
        }
    }
    private fun polish() {
        val ai=WritingTools(ime)
        if(!ai.hasPolish) { toast("请先在 AI 服务中设置润色 API");return }
        val ic=ime.currentInputConnection ?: return
        val edit=runCatching { PolishEdit.capture(ic) }.getOrElse { toast(it.message ?: "无法读取选区");return }
        var contextOn=false
        val content=LinearLayout(ime).apply { orientation=VERTICAL;setPadding(dp(8),dp(3),dp(8),dp(5)) }
        val text=TextView(ime).apply { setTextColor(boardTone(2));textSize=16f;setPadding(dp(10),dp(6),dp(10),dp(6)) }
        val holder=android.widget.ScrollView(ime).apply { addView(text) }
        val wave=SignalView(ime).apply { visibility=GONE }
        val controls=LinearLayout(ime)
        content.addView(wave,LayoutParams(-1,dp(36)))
        content.addView(holder,LayoutParams(-1,0,1f))
        content.addView(controls,LayoutParams(-1,dp(50)))
        if(!showFloat(content,228)) return
        fun button(name:String,click:()->Unit) {
            controls.addView(textButton(name,14f,click).apply {
                setTextColor(boardTone(2));background=tile(boardTone(3))
                setSingleLine()
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this,10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP)
            },LayoutParams(0,-1,1f).apply {setMargins(dp(3),dp(3),dp(3),dp(3))})
        }
        fun cancel()=button("取消") { closeFloat() }
        fun preview(value:String?) {
            wave.visibility=GONE
            controls.removeAllViews()
            text.text=if(value==null) "确认发送到 "+java.net.URI(ai.endpoint).host+" · 风格示例 "+ai.count+" 条\n\n"+edit.text
                else "润色结果\n$value\n\n原文\n"+edit.text
            if(contextOn) text.append("\n\n随请求发送的上次输出\n"+previousOutput)
            holder.scrollTo(0,0)
            if(value!=null && prefs.flag("ai_motion")) {
                text.alpha=0f;text.translationY=dp(12).toFloat()
                text.animate().translationY(0f).alpha(1f).setDuration(300).start()
            }
            cancel()
            if(previousOutput.isNotEmpty()) button(if(contextOn) "✓ 上文" else "加上文") {
                contextOn=!contextOn
                preview(value)
            }
            button("记风格") {
                controls.removeAllViews()
                text.text="将原文前 500 字保存为风格示例？以后的润色请求会把示例发给已配置的服务。"
                button("返回") { preview(value) }
                button("确认保存") {
                    ime.serviceScope.launch {
                        try { withContext(Dispatchers.IO) { ai.remember(edit.text) };toast("已收藏原文风格") }
                        catch(_:Exception) { toast("保存失败") }
                        if(content.isAttachedToWindow) preview(value)
                    }
                }
            }
            button(if(value==null) "发送润色" else "重试") {
                controls.removeAllViews();cancel()
                wave.visibility=VISIBLE
                text.text="正在润色…\n\n"+edit.text
                toolJob=ime.serviceScope.launch {
                    try {
                        val prior=if(contextOn) previousOutput else ""
                        val output=withContext(Dispatchers.IO) { ai.polish(edit.text,previous=prior) }
                        previousOutput=output.takeLast(2000)
                        contextOn=false
                        if(content.isAttachedToWindow) preview(output)
                    } catch(e:CancellationException) { throw e }
                      catch(e:Exception) { preview(value);toast(e.message ?: "润色失败") }
                }
            }
            if(value!=null) button("应用") {
                try {
                    check(!composing && ime.currentInputConnection===ic) { "请先完成选词或检查输入框" }
                    edit.apply(ic,value)
                    undoPolish=edit
                    undoUntil=SystemClock.elapsedRealtime()+12000
                    closeFloat();render()
                    toast("已应用 · 下滑 Z 撤销")
                } catch(e:Exception) { toast(e.message ?: "无法替换");closeFloat() }
            }
        }
        preview(null)
    }
    fun action(key: String) {
        if(key in listOf("⌫","↵","Del","Home","End","Paste","Cut","Undo","Redo","Clipboard","Edit","Phrases","Voice","Polish"))forgetNext()
        if(searchPanel!=null) {
            when {
                key=="⌫" && !composing -> { searchInput(key); return }
                key=="↵" && !composing -> return
                key=="Esc" && !composing -> { leaveSearch(); return }
                key in listOf("Voice","Polish","Edit","Layouts","Clipboard","Phrases","Emoji","符号","Undo","Redo",
                    "Tab","Del","Sel","Cut","Copy","Paste","Home","End") || key.startsWith("rime:") -> return
            }
        }
        if(floating!=null && searchPanel==null) closeFloat()
        if(key=="Voice" || key=="Polish") {
            if(!personal) { toast("当前输入框不允许使用语音或润色");return }
            if(composing || waiting || draft!=null) { toast("请先完成选词");return }
            if(key=="Voice") startVoice() else polish()
            return
        }
        if(key!="Undo" && key!="Edit" && key!="ABC") undoUntil=0
        if(key=="Undo" && undoPolish!=null && !composing) {
            val edit=undoPolish!!
            undoPolish=null
            val result=runCatching { edit.undo(requireNotNull(ime.currentInputConnection)) }
            if(result.isSuccess) { toast("已恢复润色前的原文");render();return }
            if(SystemClock.elapsedRealtime()<undoUntil) {
                toast("文字或光标有变化，请使用编辑器撤销")
                render()
                return
            }
        }
        if(draft!=null) { draftKey(key); return }
        val groupKey=key.startsWith("letters:")
        val letter=key.length==1 && key[0] in 'a'..'z'
        if(letter && shifted && queryUpper(key.uppercase())) return
        if(englishRun && letter) { englishSwipe(if(shifted) key.uppercase() else key); return }
        if(englishRun && key in listOf("锁定","分词","Tab")) { commit(); return }
        if((letter && shifted) || (key.length==1 && key[0] in 'A'..'Z')) {
            directEnglish(key.uppercase())
            return
        }
        if(!nativeInput && letter && Bindings.blocked(key[0],wubiOnly,literalInput)) return
        if (resolvingGlide || deferredInput.isNotEmpty() || waiting && nativeInput || (waiting && !((letter || groupKey) && groups.size<MAX_SENTENCE_KEYS) &&
                key !in listOf("⌫","Esc","↵","⇧"))) {
            deferredInput.add { action(key) }
            return
        }
        if(englishRun && (groupKey || key.startsWith("code:"))) commit()
        if(panel) { panel=false; buildRows() }
        if(key.startsWith("page:")) {
            val id=key.drop(5)
            if(id !in layout.screens) {
                Toast.makeText(ime,"此布局没有页面 · $id",Toast.LENGTH_SHORT).show()
                return
            }
            screen=id
            editing=false
            numbers=false
            buildRows()
            render()
            return
        }
        if(key in listOf("123","ABC","t9","qwerty","Edit")) screen=null
        if(editing && key in listOf("Edit","ABC","123","t9","qwerty")) {
            editing=false
            if(key=="Edit" || key=="ABC") {
                numbers=false
                buildRows()
                render()
                return
            }
            if(!composing) render()
        }
        if(nativeInput && nativeAction(key)) return
        if(key.startsWith("rime:")) {
            Toast.makeText(ime,"请先启用纯血 Rime 模式",Toast.LENGTH_SHORT).show()
            return
        }
        val now=SystemClock.elapsedRealtime()
        if(now-previous>5000 || key=="⌫") prior=emptyList()
        if(now-previous in 1..5000) elapsed+=now-previous
        previous=now
        if(key=="⌫") edits++
        if(literalInput && letter) {
            insertKey(key)
            return
        }
        when {
            key=="nextPage" || key=="prevPage" -> {
                val count=menuWords().size
                val last=(count-1).coerceAtLeast(0)/prefs.number("menu_rows",7)
                page=(page+if(key=="nextPage") 1 else -1).coerceIn(0,last)
                render()
            }
            key.startsWith("pick:") -> {
                val n=key.drop(5).toIntOrNull() ?: return
                if(n in 1..prefs.number("menu_rows",7)) menuWords()
                    .getOrNull(page*prefs.number("menu_rows",7)+n-1)?.let(::pick)
            }
            key=="分词" -> {
                if(pending.isEmpty()) return
                val end=if(focus>=fixed.size) (fixed+choices?.sentence.orEmpty()).take(focus+1).sumOf { it.code.length }
                    else groups.size
                joins.removeAll { end>it.start && end<=it.end }
                if(!cuts.add(end)) cuts.remove(end)
                refresh()
            }
            key=="锁定" -> {
                val locked=lockPrefix(choices?.sentence.orEmpty(),focus-fixed.size,pending) ?: return
                fixed.addAll(locked.first)
                pending=locked.second
                refresh()
            }
            key=="qwerty" || key=="t9" -> {
                if(simple){
                    chooseSimple(key=="t9")
                    return
                }
                val saved=CustomLayout.read(prefs.string("key_layout")).letters
                val target=when {
                    key=="t9" -> CustomLayout.nine.letters
                    saved==CustomLayout.nine.letters -> CustomLayout.default.letters
                    else -> saved
                }
                layout=layout.copy(letters=target)
                numbers=false
                buildRows()
            }
            groupKey -> {
                val letters=key.drop(8).filter { it in 'a'..'z' && !Bindings.blocked(it,wubiOnly,literalInput) }
                if(letters.isEmpty()) return
                if(shifted && uppercaseLookup) { upperQuery=true;shifted=false }
                if(literalInput || shifted) {
                    showGroup(letters,true)
                    return
                }
                if(!roomFor(1))return
                groups.add(letters)
                pending+=letters.first()
                refresh()
            }
            key.startsWith("code:") -> {
                val value=key.drop(5)
                if(literalInput){if(spaceOnly)stageLiteral(value) else ime.commitText(value)}
                else if(value.isNotEmpty() && roomFor(value.length) &&
                    value.none { Bindings.blocked(it,wubiOnly,false) }) {
                    groups.addAll(value.map { it.toString() })
                    pending+=value
                    refresh()
                }
            }
            key.startsWith("text:") -> if(spaceOnly)stageLiteral(key.drop(5)) else { commit(); prior=emptyList(); ime.commitText(key.drop(5)) }
            key.startsWith("mode:") -> { commit(); switchMode(key.drop(5)) }
            key=="language" -> switchLanguage()
            key=="reload" -> reloadSchemes()
            key=="punct" || key=="width" -> setWidth(key=="punct")
            key=="settings" || key=="schemes" -> ime.settings(if(key=="settings") -1 else 2)
            key=="picker" -> ime.getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            key=="hide" -> ime.requestHideSelf(0)
            key in listOf("Left","Right","Up","Down") -> cursor(Direction.valueOf(key))
            key.length == 1 && key[0] in 'a'..'z' -> {
                if(!roomFor(1))return
                // Rime always receives ASCII, even when the keycap is full width.
                groups.add(key)
                pending += key
                refresh()
            }
            key == "⇧" -> {
                shifted = !shifted
                keys.forEach { it.invalidate() }
            }
            key == "⌫" -> {
                when {
                    cuts.remove(groups.size) -> Unit
                    pending.isNotEmpty() -> {
                        groups.removeAt(groups.lastIndex)
                        joins.removeAll { it.end>groups.size }
                        pending = pending.dropLast(1)
                    }
                    fixed.isNotEmpty() -> {
                        val last=fixed.removeAt(fixed.lastIndex)
                        if(last.scheme=="literal")repeat(last.code.length){ groups.removeAt(groups.lastIndex) }
                        else pending=last.code
                    }
                    else -> { record(emptyList()); return ime.handleBackspaceDirectly() }
                }
                refresh()
            }
            key == "Esc" && composing -> reset()
            key == " " && composing -> commit(partial=!spaceOnly,confirm=true)
            key == "↵" && composing -> commit(raw = true)
            key == "Tab" && pending.isNotEmpty() -> lock(choices!!.sentence.first(), false)
            key == "123" || key == "ABC" -> {
                numbers = key=="123"
                buildRows()
                render()
            }
            else -> {
                commit()
                prior=emptyList()
                when (key) {
                    "↵" -> ime.handleReturnKey()
                    "Tab" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB)
                    "Esc" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_ESCAPE)
                    "Del" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_FORWARD_DEL)
                    "Home" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_MOVE_HOME)
                    "End" -> ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_MOVE_END)
                    "Undo", "Redo" -> ime.sendCombinationKeyEvents(KeyEvent.KEYCODE_Z,
                        ctrl = true, shift = key == "Redo")
                    "Sel" -> ime.currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
                    "Cut","Copy" -> copyInFuxi(key=="Cut")
                    "Paste" -> {
                        val value=if(personal)prefs.history.localPaste else null
                        if(value!=null)ime.commitText(value)
                        else ime.currentInputConnection?.performContextMenuAction(android.R.id.paste)
                    }
                    "Edit","Clipboard","Phrases","Layouts","Emoji","符号","Unicode" -> openPanel(key)
                    else -> insertKey(key)
                }
            }
        }
    }

    private fun tile(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 11 * d
    }

    private fun textButton(label: String, size: Float = 16f, click: () -> Unit) =
        TextView(ime).apply {
            text = label
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setOnClickListener { click() }
        }

    private fun button(view: View, weight: Float = 1f,active:Boolean=false) {
        val color=if(active) boardTone(4) else boardTone(2)
        when(view) {
            is TextView -> view.setTextColor(color)
            is ImageView -> view.setColorFilter(color)
        }
        view.background=tile(if(active) boardTone(3) else boardTone(0))
        strip.addView(view, LayoutParams(0, -1, weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
    }

    private fun tool(view:View,weight:Float=1f,active:Boolean=false) {
        val skin=painter.skin
        val n=strip.childCount
        val color=if(simple) { if(active) skin.accent else skin.ink } else if(active) skin.accent else skin.colors[n.coerceIn(skin.colors.indices)]
        if(view is TextView) {
            view.setTextColor(color)
            view.includeFontPadding=false
            if(view.maxLines!=2) view.setSingleLine()
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                view,8,if(view.compoundDrawables[1]!=null) 11 else 13,
                1,android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        if(view is ImageView) view.setColorFilter(color)
        view.background=android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(skin.alpha(color,55)),null,android.graphics.drawable.ColorDrawable(Color.WHITE))
        strip.addView(view,LayoutParams(0,-1,weight).apply { setMargins(dp(2),dp(3),dp(2),dp(3)) })
    }

    private fun icon(id:Int,description:String,hold:(()->Unit)?=null,click:()->Unit) {
        tool(ImageView(ime).apply {
            contentDescription=description
            setImageResource(id)
            setPadding(dp(6),dp(6),dp(6),dp(6))
            setOnClickListener { click() }
            if(hold!=null) setOnLongClickListener {
                if(haptics) keyFeedback(HapticFeedbackConstants.LONG_PRESS)
                hold()
                true
            }
        })
    }

    // Both consumers run on Dispatchers.Default. Never load a second copy in parallel.
    @Synchronized private fun predictor(id:String):NextTransformer {
        val revision=ModelFiles.predictors.revision
        nextModel?.takeIf { nextModelId==id && nextRevision===revision }?.let { return it }
        val loaded=NextTransformer.fromFile(requireNotNull(files.predictor(id)))
        nextRevision=revision
        nextModelId=id
        nextModel=loaded
        return loaded
    }
    private var nextRevision:Any?=null
    private var nextModelId=""
    private var nextModel:NextTransformer?=null
    private var nextJob:Job?=null
    // Ignore the selection update caused by our own commit during the initial delay.
    // Once reading starts, the snapshot and any pending results belong to this caret.
    private var nextSnapshotActive=false
    private var nextContext=""
    private var nextWords=emptyList<String>()
    private var predictionEpoch=0L
    private var lastPredictionAt=-1000L
    private var predictionPermission:String?=null
    private val expireNext=Runnable {
        forgetNext()
        if(!composing && !group && isShown)render()
    }
    private fun cancelNextJob(){
        val job=nextJob ?: return
        if(job.isActive){
            job.cancel()
            OfflineLM.interruptPrediction()
        }
    }
    private fun forgetNext(keepContext:Boolean=false){
        removeCallbacks(expireNext)
        cancelNextJob()
        nextJob=null
        nextSnapshotActive=false
        predictionPermission=null
        nextWords=emptyList()
        if(!keepContext)nextContext=""
    }
    fun editorCaretMoved(start:Int,end:Int){
        if(!history.moved(start,end))return
        predictionCache=PredictionCache()
        freezeRank()
        if(!nextSnapshotActive && nextJob==null)return
        val visible=nextWords.isNotEmpty()
        forgetNext()
        if(visible && !composing && !group && isShown)render()
    }
    private fun useLang(left:String)=prefs.localLang && (prefs.string("predict_mode")=="offline" ||
        left.substringAfterLast('\n').length>=prefs.number("predict_limit",4).coerceIn(1,128))

    private fun predictLocal(value:String,epoch:Long,chain:Boolean){
        val info=ime.currentInputEditorInfo ?: return
        if(!permitsHistory(info))return
        val connection=ime.currentInputConnection ?: return
        val mode=prefs.string("predict_mode")
        val langId=prefs.string("lang_file")
        // Restricted editors: use this session’s own commits without reading surrounding text.
        val readEditor=info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS==0
        val committed=EditorHistory.predictionPrefix(null,history.snapshot(null),value)
        nextContext=committed
        nextJob=ime.serviceScope.launch {
            // Resume after commit clears composition, without an extra frame timer.
            kotlinx.coroutines.yield()
            fun current()=epoch==predictionEpoch && personal && !composing &&
                connection===ime.currentInputConnection && prefs.flag("next_enabled") &&
                mode==prefs.string("predict_mode") && langId==prefs.string("lang_file") &&
                nextContext==committed
            if(!current())return@launch
            nextSnapshotActive=true
            // Once the editor-local history fills the model window, a Binder
            // read cannot add earlier text. Cursor and field changes reset it.
            val before=if(readEditor && committed.codePointCount(0,committed.length)<EditorHistory.LIMIT){
                // Binder reads can block well past the first prediction frame.
                val read=ime.serviceScope.async(Dispatchers.IO){
                    try{connection.getTextBeforeCursor(2*EditorHistory.LIMIT,0)?.toString()}
                    catch(_:Exception){null}
                }
                try{kotlinx.coroutines.withTimeoutOrNull(65){read.await()}}finally{read.cancel()}
            }else null
            if(!current() || !nextSnapshotActive)return@launch
            val left=history.localPrefix(before,value)
            if(left.isBlank())return@launch
            fun display(words:List<String>){
                if(words.isEmpty() || !current() || !nextSnapshotActive || words==nextWords)return
                val ordered=predictionOrder(nextWords,words)
                if(ordered==nextWords)return
                nextWords=ordered
                removeCallbacks(expireNext)
                postDelayed(expireNext,8000)
                render()
            }
            val request=coroutineContext[Job]
            val cache=predictionCache
            val words=withContext(Dispatchers.Default){
                val job=kotlinx.coroutines.currentCoroutineContext()[Job]!!
                val model=files.language(langId) ?: return@withContext emptyList<String>()
                try {
                    OfflineLM.predict(model,left,cache,firstPass={batch->
                        // Coalesce the two frames on fast devices. Slow inference still
                        // gets tappable predictions before the longer phrases finish.
                        if(job.isActive)postDelayed({
                            if(nextWords.isEmpty() && nextJob===request && request?.isActive==true)display(batch)
                        },if(chain)0L else 16L)
                    },preview={words->
                        if(job.isActive)post {
                            if(nextJob===request && request?.isActive==true)display(words)
                        }
                    }){job.isActive}
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    android.util.Log.w("FuxiPredict","Local prediction failed: "+e.javaClass.simpleName)
                    emptyList()
                }
            }
            display(words)
        }
    }

    private fun nextAfter(value:String,chain:Boolean=false){
        val epoch=predictionEpoch
        forgetNext()
        if(!personal || !prefs.flag("next_enabled") || value.isEmpty())return
        if(prefs.localLang)return predictLocal(value,epoch,chain)
        val context=EditorHistory.tail(value)
        nextContext=context
        val connection=ime.currentInputConnection ?: return
        nextJob=ime.serviceScope.launch {
            // Wait for the editor to apply commitText. Never request monitoring.
            kotlinx.coroutines.delay(32)
            if(epoch!=predictionEpoch || !personal || composing || !prefs.flag("next_enabled") || connection!==ime.currentInputConnection)return@launch
            val suffix=value.takeLast(10)
            var left=editorPrefix(connection)
            // Some apps update the text after the cursor notification. Never reuse another field.
            for(delayMs in listOf(40L,80L,120L)){
                if(left.endsWith(suffix))break
                kotlinx.coroutines.delay(delayMs)
                if(epoch!=predictionEpoch || composing || connection!==ime.currentInputConnection || !personal)return@launch
                left=editorPrefix(connection)
            }
            nextSnapshotActive=true
            if(epoch!=predictionEpoch || !personal || composing || !prefs.flag("next_enabled") || connection!==ime.currentInputConnection)return@launch
            if(!left.endsWith(suffix) || left.takeLast(128).none{it in '一'..'鿿' || (prefs.localLang && it in 'a'..'z') || (prefs.localLang && it in 'A'..'Z')})return@launch
            val predictorRevision=ModelFiles.predictors.revision
            val id=prefs.string("next_model","large")
            val mode=prefs.string("predict_mode")
            val result=withContext(Dispatchers.Default){
                val job=kotlinx.coroutines.currentCoroutineContext()[Job]!!
                val loaded=if(mode=="shared" && files.predictor(id)!=null)
                    runCatching{predictor(id)}.getOrNull() else null
                val words=try {
                    loaded?.localPrediction(left,"",true){job.isActive} ?: files.dictionaryNext(left)
                }catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
                loaded to words
            }
            if(!nextSnapshotActive)return@launch
            if(epoch!=predictionEpoch || !prefs.flag("next_enabled"))return@launch
            if(predictorRevision!==ModelFiles.predictors.revision || id!=prefs.string("next_model","large") || mode!=prefs.string("predict_mode"))return@launch
            if(!personal || composing || context!=nextContext || connection!==ime.currentInputConnection || !isShown)return@launch
            if(editorPrefix(connection)!=left || epoch!=predictionEpoch || !nextSnapshotActive)return@launch
            nextWords=result.second
            postDelayed(expireNext,8000)
            render()
            if(mode!="llm" && mode!="auto")return@launch
            val ai=AiProfiles(ime)
            val grant=ai.predictGrant ?: return@launch
            val prefix=CandidateRank.context(left)
            val limit=prefs.number("predict_limit",48)
            if(!CandidateRank.enabled(mode,true,true,prefix.codePointCount(0,prefix.length),limit))return@launch
            fun current()=epoch==predictionEpoch && context==nextContext && nextSnapshotActive &&
                personal && !composing && isShown && !waiting && !editing && screen==null && !group &&
                connection===ime.currentInputConnection && !preview.touching && !preview.browsing &&
                ai.predictGrant==grant && prefs.flag("next_enabled") && prefs.string("predict_mode")==mode &&
                prefs.number("predict_limit",48)==limit && ime.currentInputEditorInfo?.let {
                    permitsHistory(it) && it.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS==0 }==true
            kotlinx.coroutines.delay(maxOf(180L,lastPredictionAt+650-SystemClock.elapsedRealtime()))
            if(!current())return@launch
            try {
                // Verify that the editor still exposes the same suffix before transmitting.
                val fresh=withContext(Dispatchers.IO){
                    CandidateRank.context(connection.getTextBeforeCursor(256,0)?.toString().orEmpty())
                }
                if(!current() || fresh!=prefix || prefix.isBlank())return@launch
                lastPredictionAt=SystemClock.elapsedRealtime()
                val generated=kotlinx.coroutines.withTimeoutOrNull(2600){CloudService.predict(prefs,grant,prefix,result.first)}
                if(current())CloudService.predictStatus=grant to (generated!=null)
                if(generated==null)return@launch
                if(current()){
                    predictionPermission=grant
                    nextWords=generated
                    render()
                }
            } catch(e:CancellationException){throw e}
              catch(_:Exception){ if(current())CloudService.predictStatus=grant to false }
        }
    }
    private fun toolbar() {
        if(searchPanel!=null) {
            tool(textButton("剪贴板检索 · 输入关键词",14f) {},4f)
            tool(textButton("退出",14f) { leaveSearch() })
            return
        }
        val remaining=undoUntil-SystemClock.elapsedRealtime()
        if(undoPolish!=null && remaining>0 && personal && !panel) {
            tool(textButton("已润色 · 点此撤销",16f) { action("Undo") },5f,true)
            icon(R.drawable.ic_clip_close,"关闭撤销提示") { undoUntil=0;render() }
            removeCallbacks(expireTip);postDelayed(expireTip,remaining+10)
            return
        }
        if(nextWords.isNotEmpty() && personal && !editing && !panel && !waiting && prefs.flag("next_enabled")){
            strip.visibility=GONE
            preview.visibility=VISIBLE
            preview.nativeFrame=null
            val words=nextWords.map { Segment(it,"","prediction") }
            preview.render(emptyList(),"",Choices(emptyList(),words),pick={ item ->
                if(!composing && personal && prefs.flag("next_enabled") && item.text in nextWords &&
                    (predictionPermission==null || predictionPermission==AiProfiles(ime).predictGrant &&
                        prefs.string("predict_mode") in listOf("llm","auto")) && (spaceOnly || ime.commitText(item.text))){
                    if(spaceOnly)stageLiteral(item.text) else {nextAfter(item.text,chain=true);render()}
                }
            },cancel={forgetNext();render()},prediction=true)
            return
        }
        val tip=RecentClip.current()
        if(tip!=null && !panel && !editing && prefs.flag("clip_suggest") && !prefs.flag("private",false)
            && ime.currentInputEditorInfo?.let { clipAllowed(it) }==true) {
            val code=ClipKinds.code(tip.text)
            val target=ime.currentInputConnection
            fun insert(value:String) {
                if(target!=null && target===ime.currentInputConnection && !composing && !panel && !editing &&
                    prefs.flag("clip_suggest") && !prefs.flag("private",false) &&
                    ime.currentInputEditorInfo?.let { clipAllowed(it) }==true && RecentClip.consume(tip)) {
                    target.commitText(value,1)
                }
                render()
            }
            icon(R.drawable.ic_quick_insert,"粘贴新消息") { insert(tip.text) }
            val time=java.text.SimpleDateFormat("HH:mm",java.util.Locale.getDefault()).format(java.util.Date(tip.at))
            if(code!=null) tool(textButton(code,19f) { insert(code) },2.4f,true)
            val title=if(code==tip.text) "验证码" else tip.text.clipPrefix(24).replace('\n',' ')
            tool(textButton(title+"\n"+tip.device.clipPrefix(14)+" · "+time,12f) { insert(tip.text) }.apply {
                maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
            },4f)
            icon(R.drawable.ic_fx_squares,"剪贴板") { RecentClip.consume(tip);action("Clipboard") }
            icon(R.drawable.ic_clip_close,"关闭复制提示") { RecentClip.consume(tip);render() }
            removeCallbacks(expireTip)
            postDelayed(expireTip,(tip.at+120001-System.currentTimeMillis()).coerceAtLeast(100))
            return
        }
        val items=if(painter.polar && personal && panelTools.isNotEmpty())panelTools else layout.toolbar
        for(item in items) when(item) {
            "picker" -> icon(R.drawable.ic_baseline_language_24,"切换输入法") { action(item) }
            "reload" -> if(reloadJob?.isActive==true) tool(textButton("…",20f) {}.apply {
                contentDescription="正在重新加载方案" },active=true)
                else icon(R.drawable.ic_refresh,"强制刷新，长按选择方案",{ ime.settings(2) }) { reloadSchemes() }
            "settings" -> icon(R.drawable.ic_baseline_settings_24,"伏羲输入法设置") { ime.settings(-1) }
            "Clipboard" -> icon(R.drawable.ic_clipboard,"剪贴板，长按常用语",{ action("Phrases") }) { action(item) }
            "Phrases" -> icon(R.drawable.ic_phrases,"常用语") { action(item) }
            "tools" -> if(simple) icon(R.drawable.ic_fx_squares,"工具") { openPanel("tools") }
            "Layouts" -> if(simple) icon(R.drawable.ic_layout,"选择键盘，长按切换 26 键或九宫格",{
                chooseSimple(!prefs.flag("minimal_nine",false))
                toast(if(prefs.flag("minimal_nine",false)) "九宫格" else "26 键")
            }) { openPanel("Layouts") }
                else icon(R.drawable.ic_layout,"切换或新建布局") { action(item) }
            "theme" -> if(editing) tool(textButton("返回",13f) { returnToMain() },active=true)
                else icon(R.drawable.ic_baseline_palette_24,"主题") { ime.settings(0) }
            "width" -> tool(textButton(if(typing.wide) "全角" else "半角",11f) { setWidth(false) }.apply {
                val icon=ime.getDrawable(if(typing.wide) R.drawable.fuxi_houtian else R.drawable.fuxi_xiantian)
                icon?.setBounds(0,0,dp(19),dp(19))
                setCompoundDrawables(null,icon,null,null)
                contentDescription=if(typing.wide) "后天，全角，长按切换标点" else "先天，半角，长按切换标点"
                setOnLongClickListener {
                    if(haptics) keyFeedback(HapticFeedbackConstants.LONG_PRESS)
                    setWidth(true)
                    true
                }
            },1.13f,typing.wide)
            "punct" -> tool(textButton(if(typing.chinese) "中符" else "英符",13f) { setWidth(true) }.apply {
                contentDescription=if(typing.chinese) "中文标点，切换为英文标点" else "英文标点，切换为中文标点"
            },1.12f,typing.chinese)
            "Emoji" -> if(simple) icon(R.drawable.ic_fx_emoji,"表情") { action(item) }
                else tool(textButton("表情") { action(item) })
            "Voice" -> icon(R.drawable.ic_fx_mic,"语音输入") { action(item) }
            "Polish" -> icon(R.drawable.ic_fx_spark,"AI 润色") { action(item) }
            "Paste" -> icon(R.drawable.ic_fx_paste,"粘贴") { action(item) }
            "Edit" -> icon(R.drawable.ic_clip_edit,"编辑") { action(item) }
            "Undo" -> icon(R.drawable.ic_fx_undo,"撤销") { action(item) }
            "Redo" -> icon(R.drawable.ic_fx_redo,"重做") { action(item) }
            "hide" -> icon(R.drawable.ic_baseline_keyboard_arrow_down_24,"收起键盘") { ime.requestHideSelf(0) }
            else -> tool(textButton(ToolbarItems.labels[item] ?: item.drop(5)) { action(item) },
                active=item=="page:$screen" || item=="language" && latin || item=="Edit" && editing || item=="123" && numbers)
        }
    }

    private var removeBackCallback:(()->Unit)?=null
    private fun syncBack() {
        if(android.os.Build.VERSION.SDK_INT<33) return
        if(!subPage || !isAttachedToWindow) {
            removeBackCallback?.invoke()
            removeBackCallback=null
        } else if(removeBackCallback==null) {
            val dispatcher=findOnBackInvokedDispatcher() ?: return
            val callback=android.window.OnBackInvokedCallback { returnToMain() }
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,callback)
            removeBackCallback={ dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncBack()
    }

    private val subPage get()=floating!=null || searchPanel!=null || draft!=null || screen!=null || panel || editing || numbers || group
    fun returnToMain():Boolean {
        if(searchPanel!=null) { leaveSearch();return true }
        if(floating!=null) { closeFloat();return true }
        if(draft!=null) { draftKey("Esc"); return true }
        if(numberMenu?.showing==true) { dismissNumber(); return true }
        if(!subPage) return false
        screen=null
        group=false
        highlighted=null
        panel=false
        editing=false
        numbers=false
        buildRows()
        render()
        return true
    }

    // Also works with 3-button navigation or when Android gives the IME
    // the edge stream. Cancel the original key before navigating.
    private var edgeX=0f
    private var edgeY=0f
    private var edgeDirection=0
    private var returning=false
    override fun dispatchTouchEvent(e:android.view.MotionEvent):Boolean {
        if(e.actionMasked==android.view.MotionEvent.ACTION_DOWN){
            freezeRank()
            predictionEpoch++
            // Freeze visible predictions under the finger, including a pending network upgrade.
            cancelNextJob()
        }
        if(canAnimate)scene.touch(e)
        when(e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                returning=false
                edgeX=e.x
                edgeY=e.y
                edgeDirection=when {
                    !subPage -> 0
                    e.x<dp(16) -> 1
                    e.x>width-dp(16) -> -1
                    else -> 0
                }
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> edgeDirection=0
            android.view.MotionEvent.ACTION_MOVE,android.view.MotionEvent.ACTION_UP -> if(edgeDirection!=0) {
                val distance=(e.x-edgeX)*edgeDirection
                if(kotlin.math.abs(e.y-edgeY)>dp(24) || e.eventTime-e.downTime>450) edgeDirection=0
                else if(distance>dp(44)) {
                    edgeDirection=0
                    val cancel=android.view.MotionEvent.obtain(e)
                    cancel.action=android.view.MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    returning=true
                    returnToMain()
                }
            }
        }
        return returning || super.dispatchTouchEvent(e)
    }

    private fun copyInFuxi(cut:Boolean){
        val connection=ime.currentInputConnection ?: return
        val editor=ime.currentInputEditorInfo ?: return
        if(!personal || !clipAllowed(editor)){ toast("隐私输入时不保存选区");return }
        val text=runCatching{connection.getSelectedText(0)?.toString()}.getOrNull()
        if(text.isNullOrBlank()){ toast("请先选择要复制的文本");return }
        if(!text.fitsClipboard()){ toast("选区超过 64 KiB");return }
        val session=typingSession
        prefs.history.put(listOf(text),onLocalCopy={ saved ->
            if(!saved)toast("历史已满，请先取消一条置顶")
            else if(session===typingSession && editor===ime.currentInputEditorInfo &&
                connection===ime.currentInputConnection && personal){
                // Never issue Android's Cut action: it also writes the system clipboard.
                val removed=cut && runCatching {
                    connection.getSelectedText(0)?.toString()==text && connection.commitText("",1)
                }.getOrDefault(false)
                RecentClip.clear()
                clipboardChanged()
                toast(if(removed)"已剪切到伏羲" else "已复制到伏羲")
            }
        })
    }

    fun clipboardChanged() {
        if(prefs.clipboardAvailable(personal)) (rows.getChildAt(0) as? ClipboardPanel)?.refresh(false)
        searchPanel?.refresh(false)
        if(searchPanel==null) ((floating?.contentView as? FrameLayout)?.getChildAt(0) as? ClipboardPanel)?.refresh(false)
        if(header.childCount>0 && !composing && !group && draft==null && !panel) render()
    }
    private fun clips(phrases:Boolean,searching:Boolean):ClipboardPanel {
        val allow=prefs.clipboardAvailable(personal)
        return ClipboardPanel(ime,prefs,allow,phrases,
            { value ->
                if(searchPanel!=null) leaveSearch()
                ime.currentInputConnection?.commitText(value,1)
                RecentClip.clear()
            },
            { if(searchPanel!=null) leaveSearch(); ime.currentInputConnection?.performContextMenuAction(android.R.id.paste) },
            begin@{
                val connection=ime.currentInputConnection ?: return@begin null
                val editor=ime.currentInputEditorInfo ?: return@begin null
                val session=typingSession
                RecentClip.clear()
                val send:(String)->Boolean={ unit ->
                    session===typingSession && isShown && connection===ime.currentInputConnection &&
                        editor===ime.currentInputEditorInfo && runCatching { connection.commitText(unit,1) }.getOrDefault(false)
                }
                send
            },
            { openPanel("Edit") },{ ime.settings(15) },{ ime.settings(15,true) },searching,
            { enter,tab ->
                if(enter) {
                    val view=clips(tab,true)
                    panel=false
                    direct=false; latin=false; pure=false; numbers=false; editing=false; screen=null
                    searchPanel=view
                    buildRows();render()
                    if(!showFloat(view,330)) leaveSearch()
                } else {
                    leaveSearch()
                    openPanel(if(tab) "Phrases" else "Clipboard")
                }
            },{ if(searchPanel!=null) leaveSearch() else returnToMain() })
    }

    private fun applyPackPages(nine:Boolean){
        if(!simple && InterfaceState.owner(ime)!=null && prefs.string("key_layout").isNotEmpty())return
        val part=if(!simple)"布局" else if(nine)"极简九宫" else "极简26"
        ResourcePacks.active(ime,part)?.pages?.get(part)?.let { layout=layout.copy(letters=it) }
        ResourcePacks.active(ime,"数字页")?.pages?.get("数字页")?.let { layout=layout.copy(numbers=it) }
    }

    private fun chooseSimple(nine:Boolean) {
        prefs.set("minimal_nine",nine)
        layout=DefaultPages.resolve(ResourcePacks.defaults(ime).pages,"",true,nine)
        applyPackPages(nine)
        panel=false
        editing=false
        numbers=false
        screen=null
        buildRows()
        render()
    }

    private fun boardTone(i:Int)=if(simple) prefs.simpleColor(i) else prefs.color(i)

    private fun simplePanel(layouts:Boolean,exit:()->Unit):View {
        val grid=LinearLayout(ime).apply { orientation=VERTICAL }
        val nine=prefs.flag("minimal_nine",false)
        fun row()=LinearLayout(ime).also { grid.addView(it,LayoutParams(-1,0,1f)) }
        fun LinearLayout.cell(label:String,drawable:Int,selected:Boolean=false,click:()->Unit){
            val ink=if(selected) painter.skin.accent else painter.skin.ink
            addView(TextView(ime).apply {
                text=label
                textSize=14f
                gravity=Gravity.CENTER
                setTextColor(ink)
                isSelected=selected
                background=painter.skin.toolbar(0,resources.displayMetrics.density,selected)
                val image=ime.getDrawable(drawable)?.mutate()
                image?.setBounds(0,0,dp(22),dp(22))
                image?.setTint(ink)
                setCompoundDrawables(null,image,null,null)
                compoundDrawablePadding=dp(4)
                setOnClickListener { click() }
            },LayoutParams(0,-1,1f).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) })
        }
        if(layouts){
            row().apply {
                cell("26 键",R.drawable.ic_layout,!nine){ chooseSimple(false) }
                cell("九宫格",R.drawable.ic_fx_squares,nine){ chooseSimple(true) }
            }
            row().apply {
                cell("数字键盘",R.drawable.ic_fx_squares){ exit();action("123") }
                cell("返回",R.drawable.ic_fx_prev){ exit() }
            }
        }else{
            row().apply {
                cell("键盘",R.drawable.ic_layout){ openPanel("Layouts") }
                cell("剪贴板",R.drawable.ic_clipboard){ exit();action("Clipboard") }
                cell("常用语",R.drawable.ic_phrases){ exit();action("Phrases") }
                cell("编辑",R.drawable.ic_clip_edit){ exit();action("Edit") }
            }
            row().apply {
                cell("语音",R.drawable.ic_fx_mic){ exit();action("Voice") }
                cell("表情",R.drawable.ic_fx_emoji){ exit();action("Emoji") }
                cell("输入方案",R.drawable.ic_fx_book){ exit();ime.settings(2) }
                cell("设置",R.drawable.ic_baseline_settings_24){ exit();ime.settings(-1) }
            }
            row().apply {
                cell("切换输入法",R.drawable.ic_baseline_language_24){ exit();action("picker") }
                cell("完整模式",R.drawable.ic_fx_shelf){
                    InterfaceState.changeMode(ime,false)
                    exit()
                    ime.requestHideSelf(0)
                    toast("下次打开键盘时恢复完整模式")
                }
                cell("返回",R.drawable.ic_fx_prev){ exit() }
            }
        }
        return grid
    }

    private fun openPanel(kind:String) {
        closeFloat()
        dismissNumber()
        if(kind in listOf("Clipboard","Phrases") && prefs.flag("clip_up",false)) {
            if(panel) returnToMain()
            if(showFloat(clips(kind=="Phrases",false),380)) return
        }
        if(kind=="Edit") {
            screen=null
            panel=false
            editing=true
            buildRows()
            render()
            return
        }
        panel=true
        syncBack()
        keys.forEach { it.cancel() }
        rows.removeAllViews()
        val exit={ panel=false; buildRows(); render() }
        val view=if(simple && kind in listOf("tools","Layouts")) simplePanel(kind=="Layouts",exit)
        else if(kind=="Layouts") LayoutPicker(ime,prefs,
            if(ResourcePacks.selected(ime,"布局")==null && ResourcePacks.selected(ime,"数字页")==null) layout else CustomLayout.read(prefs.string("key_layout")),{ chosen ->
            editing=false
            numbers=false
            screen=null
            ResourcePacks.choose(ime,"布局",null)
            layout=chosen
            applyPackPages(false)
            updateBackground()
            exit()
        },exit)
        else if(kind=="Clipboard" || kind=="Phrases") {
            clips(kind=="Phrases",false)
        }
        else if(kind=="Unicode") HexPanel(ime,prefs,::literal,{ ime.handleBackspaceDirectly() },exit)
        else PalettePanel(ime,prefs,kind=="Emoji",personal,::literal,
            { typing.key(it) },
            { if(it=="⌫") ime.handleBackspaceDirectly() else ime.handleReturnKey() },exit,
            toggleSymbols=if(direct) null else ({ setWidth(true) }))
        rows.addView(view,LayoutParams(-1,-1))
    }

    private var reverseJob:Job?=null
    private var reverseRequest:Pair<String,Scheme>?=null
    private var reverseHint=""
    private fun showReverse() {
        if(!prefs.flag("reverse_code",false) || prefs.flag("reverse_upper",false) && !upperQuery) return
        val index=preview.rolling.takeIf { it>=0 } ?: preview.nativeFrame?.selected ?: 0
        val word=menuWords().getOrNull(index)
        if(word==null || word.text.none { it in '㐀'..'鿿' }) {
            reverseJob?.cancel()
            reverseRequest=null
            return
        }
        val source=when(word.scheme) {
            "wubi86" -> Scheme.Wubi
            "natural" -> Scheme.Natural
            "pinyin" -> Scheme.Pinyin
            else -> selection.singleOrNull()?.scheme
        }
        val requested=listOf(null,Scheme.Wubi,Scheme.Pinyin,Scheme.Natural).getOrNull(prefs.number("reverse_target",0))
        val target=requested?.takeIf { it!=source } ?: if(source==Scheme.Wubi) Scheme.Pinyin else Scheme.Wubi
        val request=word.text to target
        fun update()=preview.reverse(reverseHint)
        if(request==reverseRequest) { update();return }
        reverseJob?.cancel()
        reverseRequest=request
        reverseHint=""
        reverseJob=ime.serviceScope.launch {
            kotlinx.coroutines.delay(65)
            val code=withContext(Dispatchers.IO) {
                try { files.reverse(word.text,target) } catch(_:java.io.IOException) { null }
            } ?: return@launch
            reverseHint=code
            if(composing && request==reverseRequest) update()
        }
    }

    val movingWords get()=composing && draft==null && !panel
    fun punctuationTap(value:String) {
        if(!movingWords) { action(value);return }
        val delta=if(value=="，") -1 else 1
        if(waiting) { deferredInput.add { if(movingWords) punctuationTap(value) };return }
        if(nativeInput) {
            val caret=preview.nativeFrame?.caret ?: pending.length
            nativeSend(if(delta<0) 0xff51 else 0xff53,4) {
                nativeSend(RimeSession.CARET+(caret+delta).coerceIn(0,pending.length))
            }
            return
        }
        val count=fixed.size+choices?.sentence.orEmpty().size
        if(count>1 && !englishRun) {
            val to=(focus+delta).coerceIn(0,count-1)
            if(to!=focus) edit(to)
        }
    }
    fun roll(steps:Int,finish:Boolean=false) {
        if(!::preview.isInitialized) return
        val words=menuWords()
        if(finish) {
            val word=words.getOrNull(preview.rolling)
            preview.rolling=-1
            if(steps!=0 && word!=null && !waiting) pick(word) else if(movingWords) render()
            return
        }
        if(waiting || words.isEmpty()) return
        cloudJob?.cancel()
        val start=preview.nativeFrame?.selected ?: 0
        freezeRank()
        preview.rolling=((start+steps)%words.size+words.size)%words.size
        render()
    }
    fun halfStop()=literal(".")
    fun matrixInput(value:String)=literal(value)
    fun slideDelete(forward:Boolean) {
        if(forward && !composing && searchPanel==null && draft==null)
            ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_FORWARD_DEL)
        else action("⌫")
    }
    private fun render() {
        syncBack()
        if(group) return
        draft?.let { drawDraft(it); return }
        keys.forEach { it.invalidate() }
        scene.composition(composing)
        preview.visibility=if(composing) VISIBLE else GONE
        strip.visibility=if(composing) GONE else VISIBLE
        if(!composing) {
            upperQuery=false
            reverseJob?.cancel();reverseRequest=null
            preview.rolling=-1
            preview.resetPosition()
            strip.removeAllViews()
            toolbar()
            return
        }
        // Retain the last complete frame until the current request wins.
        if(keepCandidates(waiting,preview.hasSnapshot)) return
        preview.render(fixed,pending,choices,page,focus,::pick,::edit,::reset,cuts,upperQuery)
        showReverse()
    }

    private fun literal(value: String) {
        if(draft!=null) { draftKey(value); return }
        if (waiting || deferredInput.isNotEmpty()) {
            deferredInput.add { literal(value) }
        } else if(nativeInput && composing) {
            nativeSend(RimeSession.COMMIT)
            deferredInput.add { literal(value) }
        } else {
            commit()
            prior=emptyList()
            if(spaceOnly)stageLiteral(value) else if(ime.commitText(value) && value.length<=8) logOutput(value,"palette")
        }
    }

    fun showGroup(symbols:String,letters:Boolean=false,forceEnglish:Boolean=false) {
        group = true
        syncBack()
        preview.hideBubble()
        preview.visibility=GONE
        strip.visibility=VISIBLE
        highlighted = null
        strip.removeAllViews()
        for(symbol in longPressValues(symbols,letters)) {
            button(textButton(if(letters) label(symbol) else symbol,20f) {
                dismissGroup()
                if(letters && (forceEnglish || shifted || literalInput)) holdAction(symbol) else if(letters) action(symbol) else literal(symbol)
            }.apply {
                if(!letters) contentDescription=symbolHint(symbol)
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this,8,20,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                maxLines=1
            })
        }
        button(textButton("×",18f) { dismissGroup() }.apply {
            contentDescription="关闭"
            if(!letters) androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this,8,16,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        },if(letters) 1f else 2.5f)
    }

    private val groupFrom=IntArray(2)
    private val groupTo=IntArray(2)
    fun trackGroup(source: View, x: Float, y: Float) {
        if (!group) return
        val from = groupFrom
        val to = groupTo
        source.getLocationOnScreen(from)
        strip.getLocationOnScreen(to)
        val tx = x + from[0] - to[0]
        val ty = y + from[1] - to[1]
        val next = if (ty >= -dp(12) && ty <= strip.height) strip.childAtX(tx)
        else null
        if (highlighted == next) return
        highlighted?.background = tile(if(simple) boardTone(0) else 0xad18284c.toInt())
        highlighted = next
        val hint=strip.getChildAt(strip.childCount-1) as? TextView
        if(hint!=null) hint.text=if(next===hint) "×" else next?.contentDescription ?: "×"
        next?.background = tile(if(simple) boardTone(5) else 0xff28776d.toInt())
    }

    fun releaseGroup() {
        highlighted?.performClick()
        highlighted = null
    }

    fun dismissGroup() {
        if (!group) return
        group = false
        highlighted = null
        render()
    }
}
