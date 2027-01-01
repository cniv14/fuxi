package cn.fuxi.input.fuxi

import android.content.ClipboardManager
import android.content.Context
import cn.fuxi.R
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.*

internal fun android.content.ClipData.markedSensitive()=Build.VERSION.SDK_INT>=24 &&
    description.extras?.getBoolean("android.content.extra.IS_SENSITIVE",false)==true

// Never resolve URIs or coerce non-text data. This also handles multi-item clips.
internal fun android.content.ClipData?.textItems():List<String> {
    val clip=this
    return if(clip==null || clip.markedSensitive()) emptyList()
    else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }.filter { it.isNotBlank() }
}

internal fun ClipboardManager.safeTextItems():List<String> = try { primaryClip.textItems() }
    catch(_:SecurityException) { emptyList() }

internal const val MIRROR_LABEL="cn.fuxi.history.top"
internal fun ClipboardManager.incomingTexts():List<String> = try {
    val clip=primaryClip
    if(clip?.description?.label?.toString()==MIRROR_LABEL) emptyList() else clip.textItems()
} catch(_:SecurityException) { emptyList() }

internal object ClipRail {
    val tools=listOf("检索","剪贴历史","置顶","常用语","分类","系统粘贴","记录","收录","清理未置顶历史","文本编辑","剪贴板设置")
    fun order(p:FuxiPrefs)=(p.string("clip_order").split("|")+tools).filter { it in tools }.distinct()
    fun hidden(p:FuxiPrefs)=p.string("clip_hidden").split("|").filter { it in tools }.toSet()
}

internal class ClipboardPanel(context:Context,private val prefs:FuxiPrefs,private var personal:Boolean,
    startPhrases:Boolean,private val paste:(String)->Unit,private val systemPaste:()->Unit,
    private val beginTyping:()->((String)->Boolean)?,
    private val edit:()->Unit,private val manage:()->Unit,private val newPhrase:()->Unit,private val searching:Boolean,private val search:(Boolean,Boolean)->Unit,private val exit:()->Unit):LinearLayout(context) {
    private val mayRecord=personal
    private val manager=context.getSystemService(ClipboardManager::class.java)
    private val skin=KeyboardSkin(prefs)
    private var batch=0
    private var generation=0
    private var pinnedOnly=false
    private val compact=prefs.flag("clip_compact",false)
    private val font=prefs.number("clip_size",15)
    private val pager=LinearLayout(context)
    private val accent=skin.accent
    private val ink=skin.ink
    private val bar=LinearLayout(context)
    var query=""
        private set
    private var category=0
    private var showKinds=false
    private val lookup=Runnable { render() }
    fun type(value:String) {
        if(typing!=null)return
        query=if(value=="⌫") {
            if(query.isEmpty()) "" else query.substring(0,query.offsetByCodePoints(query.length,-1))
        } else (query+value).clipPrefix(80)
        batch=0; resetScroll=true
        generation++
        removeCallbacks(lookup)
        postDelayed(lookup,100)
    }
    private fun rail(title:String,active:Boolean=false,click:()->Unit) {
        bar.addView(label(title,12,if(active) skin.onPrimary else ink).apply {
            gravity=Gravity.CENTER
            setPadding(0,0,0,0)
            background=skin.toolbar(1,density,active)
            if(active) background=android.graphics.drawable.GradientDrawable().apply { setColor(skin.primary);cornerRadius=dp(9).toFloat() }
            setOnClickListener { click() }
        },LayoutParams(-1,dp(38)).apply { bottomMargin=dp(3) })
    }
    private val list=ListView(context)
    private var phrases=personal && startPhrases
    private val intervals=listOf(30,60,100,200,400)
    private var interval=prefs.number("clip_type_ms",100).takeIf{it in intervals} ?: 100
    private var typing:Runnable?=null
    private fun speedButton(){
        rail(interval.toString()+"ms"){
            interval=intervals[(intervals.indexOf(interval)+1)%intervals.size]
            prefs.set("clip_type_ms",interval)
            if(typing!=null)typingBar() else render()
        }
    }
    private fun typingBar(){
        bar.removeAllViews()
        rail("停止",true){stopTyping(false)}
        speedButton()
        (bar.parent as? ScrollView)?.scrollTo(0,0)
    }
    private fun stopTyping(done:Boolean){
        val task=typing ?: return
        typing=null
        removeCallbacks(task)
        list.isEnabled=true
        list.alpha=1f
        pager.visibility=GONE
        if(done)selection.clear()
        if(done && prefs.flag("clip_return",false))exit() else render()
    }
    private fun typeSelection(){
        if(typing!=null || !isAttachedToWindow)return
        val text=selection.joined()
        if(text.isEmpty() || !text.fitsClipboard())return
        val send=beginTyping() ?: return
        val units=typingUnits(text)
        var index=0
        generation++
        removeCallbacks(lookup)
        list.isEnabled=false
        list.alpha=.65f
        pager.removeAllViews()
        val status=label("逐字输入",13,accent)
        pager.addView(status,LayoutParams(0,-1,1f))
        pager.addView(label("停止",14,accent).apply {
            gravity=Gravity.CENTER
            setOnClickListener {stopTyping(false)}
        },LayoutParams(dp(68),-1))
        pager.visibility=VISIBLE
        val task=object:Runnable {
            override fun run(){
                if(typing!==this)return
                if(!isShown || !send(units[index])){
                    stopTyping(false)
                    return
                }
                if(typing!==this)return
                index++
                status.text="逐字输入  $index / "+units.size
                if(index==units.size)stopTyping(true) else postDelayed(this,interval.toLong())
            }
        }
        typing=task
        typingBar()
        post(task)
    }
    private fun insertText(value:String) {
        if(typing!=null)return
        selection.clear()
        paste(value)
        if(prefs.flag("clip_return",false)) exit() else render()
    }
    private val selection=ClipSelection()
    private fun select(value:String) {
        if(typing!=null)return
        if(!selection.toggle(value)) Toast.makeText(context,"一次最多选 50 条，合计 64 KiB",Toast.LENGTH_SHORT).show()
        confirming=false
        enabling=false
        render()
    }
    private var confirming=false
    private var enabling=false
    private var entries=emptyList<ClipEntry>()
    private var saved=emptyList<String>()
    private fun dp(n:Int)=(resources.displayMetrics.density*n+.5f).toInt()
    private val density=resources.displayMetrics.density
    private var resetScroll=true
    private fun label(s:String,size:Int=14,color:Int=ink)=TextView(context).apply {
        text=s
        textSize=size.toFloat()
        setTextColor(color)
        gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(9),0,dp(6),0)
        maxLines=2
        ellipsize=TextUtils.TruncateAt.END
    }
    private fun LinearLayout.icon(res:Int,title:String,active:Boolean=false,tone:Int=8,click:()->Unit) {
        val rail=this===bar
        val params=if(rail) LayoutParams(-1,dp(40)) else LayoutParams(dp(37),-1)
        addView(ImageButton(context).apply {
            contentDescription=title
            if(Build.VERSION.SDK_INT>=26) tooltipText=title
            else setOnLongClickListener { Toast.makeText(context,title,Toast.LENGTH_SHORT).show(); true }
            setImageResource(res)
            scaleType=ImageView.ScaleType.CENTER_INSIDE
            val inset=dp(if(rail) 6 else 5)
            setPadding(inset,inset,inset,inset)
            isSelected=active
            setColorFilter(if(active) skin.onPrimary else skin.colors[tone])
            background=when {
                active -> android.graphics.drawable.GradientDrawable().apply {
                    setColor(skin.primary)
                    cornerRadius=dp(11).toFloat()
                }
                rail -> skin.toolbar(tone,density,false)
                else -> context.getDrawable(android.R.drawable.list_selector_background)
            }
            setOnClickListener {
                if(prefs.flag("haptics")) keyFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                click()
            }
        },params.apply { setMargins(dp(1),dp(2),dp(1),dp(2)) })
    }

    private val adapter=object:BaseAdapter() {
        override fun getCount()=entries.size
        override fun getItem(position:Int)=entries[position]
        override fun getItemId(position:Int)=position.toLong()
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
            val item=getItem(position)
            val value=item.text
            val row=(convertView as? LinearLayout) ?: LinearLayout(context).apply {
                layoutParams=AbsListView.LayoutParams(-1,dp(if(compact) maxOf(42,font*2) else maxOf(56,font*3)))
            }
            row.removeAllViews()
            row.descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
            val order=selection.position(value)
            val selected=order>0
            row.background=skin.toolbar(if(selected) 3 else if(item.pinned) 1 else 8,density,selected || item.pinned)
            val prefix=if(selected) "〔$order〕 " else ""
            val lines=LinearLayout(context).apply {
                orientation=VERTICAL
                gravity=Gravity.CENTER_VERTICAL
            }
            lines.addView(label(prefix+value.clipPrefix(180),font,if(selected || item.pinned) accent else ink).apply {
                maxLines=if(compact) 1 else 2
            })
            if(item.at>0 && prefs.flag("clip_metadata")) {
                val date=java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.getDefault()).format(java.util.Date(item.at))
                lines.addView(label(item.device+" · "+date+" · "+ClipKinds.names[ClipKinds.kind(value)],11,accent).apply { maxLines=1 })
                row.layoutParams=AbsListView.LayoutParams(-1,dp(if(compact) maxOf(48,font*2+12) else maxOf(66,font*3+16)))
            } else row.layoutParams=AbsListView.LayoutParams(-1,dp(if(compact) maxOf(42,font*2) else maxOf(56,font*3)))
            // Bind the actual value, including row zero, independently of ListView focus.
            lines.setOnClickListener {
                if(selection.size>0)select(value) else insertText(value)
            }
            lines.setOnLongClickListener { select(value);true }
            row.addView(lines,LayoutParams(0,-1,1f))
            if(selection.size>0) {
                row.icon(if(selected) R.drawable.ic_clip_check else R.drawable.ic_clip_add,
                    if(selected) "取消选择" else "加入拼接",selected) { select(value) }
                return row
            }
            if(phrases) {
                if(position>0) row.icon(R.drawable.ic_clip_top,"移到最前") {
                    prefs.phrases=listOf(value)+saved
                    resetScroll=true
                    render()
                }
            } else if(value.fitsClipboard()) {
                val favorite=value in saved
                row.icon(R.drawable.ic_clip_star,if(favorite) "移出常用语" else "加入常用语",favorite,3) {
                    prefs.phrases=if(favorite) saved-value else listOf(value)+saved
                    render()
                }
                row.icon(R.drawable.ic_clip_pin,if(item.pinned) "取消置顶" else "置顶",item.pinned,1) {
                    prefs.history.put(listOf(value),!item.pinned)
                    render()
                }
            }
            row.icon(R.drawable.ic_clip_trash,"删除",tone=5) {
                if(phrases) prefs.phrases=saved-value else {
                    prefs.history.delete(value)
                }
                render()
            }
            return row
        }
    }
    // A sync notification between DOWN and UP must not replace the row under the finger.
    private var interacting=false
    private var pendingRefresh=false
    private var pendingRead=false
    private val delayedRefresh=Runnable {
        if(!interacting && isAttachedToWindow) {
            if(pendingRefresh) {
                pendingRefresh=false
                refresh(false)
            } else if(pendingRead) render()
        }
    }
    override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean {
        when(event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                interacting=true
                removeCallbacks(delayedRefresh)
            }
            android.view.MotionEvent.ACTION_UP,android.view.MotionEvent.ACTION_CANCEL -> {
                interacting=false
                postDelayed(delayedRefresh,160)
            }
        }
        return super.dispatchTouchEvent(event)
    }
    fun refresh(record:Boolean=true) {
        if(typing!=null)return
        if(!record && interacting) { pendingRefresh=true; return }
        if(record && mayRecord && prefs.history.localPaste==null && (prefs.flag("auto_clips",true) || prefs.flag("remember_clips",false)))
            prefs.capture(manager.incomingTexts())
        confirming=false
        if(!phrases) {
            if(selection.size==0 && (record || batch==0 && list.firstVisiblePosition==0)) { batch=0; resetScroll=true }
            render()
        }
    }
    override fun onDetachedFromWindow() {
        typing?.let { removeCallbacks(it) }
        typing=null
        list.isEnabled=true
        list.alpha=1f
        selection.clear()
        interacting=false
        pendingRefresh=false
        pendingRead=false
        removeCallbacks(delayedRefresh)
        removeCallbacks(lookup)
        generation++
        super.onDetachedFromWindow()
    }
    private fun switchTab(toPhrases:Boolean=false,pins:Boolean=false) {
        selection.clear()
        val leavingPhrases=phrases && !toPhrases
        category=0; showKinds=false
        phrases=toPhrases
        pinnedOnly=pins
        confirming=false
        enabling=false
        batch=0
        resetScroll=true
        if(leavingPhrases) refresh() else render()
    }
    private fun render() {
        if(typing!=null)return
        removeCallbacks(lookup)
        pendingRead=false
        val ticket=++generation
        if(!personal || phrases) { drawEntries(0,emptyList()); return }
        prefs.history.read(batch,pinnedOnly,query,category) { page,count,items ->
            // A query started before DOWN can finish while the user is holding a row.
            // Requery after release instead of rebinding the touched position.
            if(ticket==generation && interacting) pendingRead=true
            else if(ticket==generation) {
                batch=page
                drawEntries(count,items)
            }
        }
    }
    private fun drawEntries(count:Int,history:List<ClipEntry>) {
        pager.removeAllViews()
        pager.visibility=GONE
        bar.removeAllViews()
        if(!personal) {
            bar.icon(R.drawable.ic_clip_back,"返回键盘",click=exit)
            rail("显示") { personal=true; render() }
            empty.text="隐私输入 · 历史已隐藏，点此系统粘贴"
            empty.setOnClickListener { systemPaste() }
            return
        }
        saved=prefs.phrases
        entries=if(phrases) saved.filter { it.contains(query,true) }.map { ClipEntry(it,false) } else history
        if(searching) {
            pager.visibility=VISIBLE
            pager.addView(label(query.ifEmpty { "检索内容或设备名" },14,accent).apply {
                maxLines=1; ellipsize=TextUtils.TruncateAt.START
            },LayoutParams(0,-1,1f))
            pager.icon(R.drawable.ic_clip_close,"清空检索") { query=""; type("") }
        }
        when {
            selection.size>0 -> {
                rail("粘贴 "+selection.size,true) {
                    val text=selection.joined()
                    if(text.fitsClipboard() && text.isNotEmpty()) insertText(text)
                    else Toast.makeText(context,"请减少选择",Toast.LENGTH_SHORT).show()
                }
                rail("逐字"){typeSelection()}
                rail("复制到系统") {
                    val text=selection.joined()
                    if(text.isNotEmpty() && text.fitsClipboard()){
                        try {
                            manager.setPrimaryClip(android.content.ClipData.newPlainText(MIRROR_LABEL,text))
                            prefs.history.forgetLocal()
                            selection.clear()
                            Toast.makeText(context,"已复制到系统剪贴板",Toast.LENGTH_SHORT).show()
                            render()
                        }catch(_:SecurityException){
                            Toast.makeText(context,"系统拒绝写入剪贴板",Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                rail(selection.label) {
                    if(selection.next()) render()
                    else Toast.makeText(context,"加入分隔符会超过 64 KiB，已保留连写。请先减少选择。",Toast.LENGTH_SHORT).show()
                }
                rail("取消") { selection.clear(); render() }
                speedButton()
            }
            confirming || enabling -> {
                rail(if(enabling) "开启记录" else "清未置顶",true) {
                    if(enabling) { prefs.set("auto_clips",true); enabling=false; refresh() }
                    else { prefs.history.clearUnpinned(); confirming=false; render() }
                }
                rail("取消") { enabling=false; confirming=false; render() }
            }
            showKinds -> {
                rail("返回") { showKinds=false; render() }
                ClipKinds.names.forEachIndexed { index,title ->
                    rail(title,index==category) { category=index; showKinds=false; batch=0; resetScroll=true; render() }
                }
            }
            else -> {
                bar.icon(R.drawable.ic_clip_back,"返回键盘",click=exit)
                bar.icon(R.drawable.ic_fx_search,if(searching) "收回" else "检索",searching,4) { search(!searching,phrases) }
                bar.icon(R.drawable.ic_clipboard,"剪贴历史",!phrases && !pinnedOnly,0) { switchTab() }
                bar.icon(R.drawable.ic_clip_pin,"置顶",!phrases && pinnedOnly,1) { switchTab(pins=true) }
                bar.icon(R.drawable.ic_phrases,"常用语",phrases,2) { switchTab(toPhrases=true) }
                if(phrases) {
                    rail("新建",click=newPhrase)
                    rail("收录") {
                        val text=manager.safeTextItems().firstOrNull()
                        if(text!=null && text.fitsClipboard()) { prefs.phrases=listOf(text)+saved; render() }
                    }
                } else {
                    bar.icon(R.drawable.ic_fx_shelf,"分类",category!=0,3) { showKinds=true; render() }
                    bar.icon(R.drawable.ic_fx_paste,"系统粘贴",tone=1,click=systemPaste)
                    val enabled=prefs.flag("auto_clips",true)
                    if(mayRecord) bar.icon(R.drawable.ic_fx_book,"记录",enabled,2) {
                        if(enabled) prefs.set("auto_clips",false) else enabling=true
                        render()
                    }
                    if(!enabled) bar.icon(R.drawable.ic_clip_add,"收录") {
                        val incoming=manager.incomingTexts().filter { it.fitsClipboard() }
                        if(incoming.isNotEmpty()) { prefs.history.put(incoming); switchTab() }
                    }
                    if(!pinnedOnly) bar.icon(R.drawable.ic_clip_trash,"清理未置顶历史",tone=5) { confirming=true; render() }
                }
                if(!searching) bar.icon(R.drawable.ic_clip_edit,"文本编辑",tone=3,click=edit)
                bar.icon(R.drawable.ic_baseline_settings_24,"剪贴板设置",click=manage)
                val order=ClipRail.order(prefs)
                val hidden=ClipRail.hidden(prefs)
                val tools=(0 until bar.childCount).map { bar.getChildAt(it) }
                bar.removeAllViews()
                tools.sortedBy { order.indexOf(it.contentDescription?.toString()) }.forEach {
                    if(it.contentDescription?.toString() !in hidden) bar.addView(it)
                }
            }
        }
        if(!phrases && count>ClipboardStore.PAGE) {
            pager.visibility=VISIBLE
            val last=(count-1)/ClipboardStore.PAGE
            fun turn(page:Int) {
                if(page !in 0..last) return
                batch=page;resetScroll=true;render()
            }
            pager.icon(R.drawable.ic_clip_prev,"上一页") { turn(batch-1) }
            pager.addView(label("${batch+1}/${last+1}",12,accent).apply {
                gravity=Gravity.CENTER
                setOnClickListener { turn(0) }
            },LayoutParams(if(searching) dp(72) else 0,-1,if(searching) 0f else 1f))
            pager.icon(R.drawable.ic_clip_next,"下一页") { turn(batch+1) }
        }
        val first=list.firstVisiblePosition
        val top=list.getChildAt(0)?.top ?: 0
        adapter.notifyDataSetChanged()
        if(resetScroll) list.setSelection(0)
        else if(entries.isNotEmpty()) list.setSelectionFromTop(first.coerceIn(0,entries.lastIndex),top)
        resetScroll=false
        empty.text=if(query.isNotEmpty() || category!=0) "没有匹配内容，点此重置" else if(phrases) "点此新建常用语，或在历史中点星标" else if(pinnedOnly) "点历史中的图钉，将内容置顶" else "点此使用系统粘贴"
        empty.setOnClickListener { if(query.isNotEmpty() || category!=0) { category=0;query="";type("") } else if(phrases) newPhrase() else if(pinnedOnly) switchTab() else systemPaste() }
    }
    private val empty=label("",14,accent).apply { gravity=Gravity.CENTER }
    init {
        orientation=HORIZONTAL
        background=skin.backdrop()
        setPadding(dp(3),0,dp(3),dp(2))
        bar.orientation=VERTICAL
        val side=ScrollView(context).apply { addView(bar) }
        val content=LinearLayout(context).apply { orientation=VERTICAL }
        addView(content,LayoutParams(0,-1,1f).apply { marginStart=dp(5) })
        addView(side,if(prefs.flag("clip_right",false)) 1 else 0,LayoutParams(dp(prefs.number("clip_width",54).coerceIn(42,82)),-1))
        list.adapter=adapter
        list.setOnItemClickListener { _,_,position,_ ->
            val value=entries.getOrNull(position)?.text ?: return@setOnItemClickListener
            if(selection.size>0) select(value) else insertText(value)
        }
        list.setOnItemLongClickListener { _,_,position,_ ->
            entries.getOrNull(position)?.let { select(it.text) }
            true
        }
        list.divider=null
        list.dividerHeight=dp(3)
        content.addView(empty,LayoutParams(-1,0,1f))
        list.emptyView=empty
        content.addView(list,LayoutParams(-1,0,1f))
        content.addView(pager,LayoutParams(-1,dp(36)))
        if(phrases) render() else refresh()
    }
}

/** Short-lived suggestions are never saved in preferences or learning data. */
internal object RecentClip {
    @Volatile private var latest:ClipEntry?=null
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private var expiry:Runnable?=null
    private var observed=0L
    @Synchronized fun offer(text:String,origin:ClipOrigin) {
        latest=if(text.isNotBlank() && text.fitsClipboard() && System.currentTimeMillis()-origin.at in -30000L..120000L)
            ClipEntry(text,false,origin.device,origin.at) else null
        expiry?.let { handler.removeCallbacks(it) }
        expiry=latest?.let { entry ->
            val timer=object:Runnable {
                override fun run() {
                    synchronized(RecentClip) { if(expiry===this) clear() }
                }
            }
            handler.postDelayed(timer,(entry.at+120001-System.currentTimeMillis()).coerceIn(1L,120000L))
            timer
        }
    }
    fun local(manager:ClipboardManager,event:Boolean) {
        val clip=try { manager.primaryClip } catch(_:SecurityException) { null }
        if(clip?.description?.label?.toString()==MIRROR_LABEL) return
        val value=clip.textItems().firstOrNull()
        if(value==null) { clear();return }
        val at=if(Build.VERSION.SDK_INT>=26) clip!!.description.timestamp else if(event) System.currentTimeMillis() else return
        if(at>0 && at==observed) return
        observed=at
        offer(value,ClipOrigin(Build.MODEL,if(at>0) at else System.currentTimeMillis()))
    }
    fun current()=latest?.takeIf { System.currentTimeMillis()-it.at in -30000L..120000L }
    // A sync worker may replace the suggestion before the UI has redrawn.
    @Synchronized fun consume(expected:ClipEntry):Boolean {
        if(current()!==expected) return false
        clear()
        return true
    }
    @Synchronized fun clear() {
        latest=null
        expiry?.let { handler.removeCallbacks(it) }
        expiry=null
    }
}
