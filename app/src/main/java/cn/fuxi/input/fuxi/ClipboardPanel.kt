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

// Never resolve URIs or coerce non-text data. This also handles multi-item clips.
internal fun android.content.ClipData?.textItems():List<String> {
    val clip=this
    return if(clip==null || Build.VERSION.SDK_INT>=24 &&
        clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE",false)==true) emptyList()
    else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }.filter { it.isNotBlank() }
}

internal fun ClipboardManager.safeTextItems():List<String> = try { primaryClip.textItems() }
    catch(_:SecurityException) { emptyList() }

internal const val MIRROR_LABEL="cn.fuxi.history.top"
internal fun ClipboardManager.incomingTexts():List<String> = try {
    val clip=primaryClip
    if(clip?.description?.label?.toString()==MIRROR_LABEL) emptyList() else clip.textItems()
} catch(_:SecurityException) { emptyList() }

internal class ClipboardPanel(context:Context,private val prefs:FuxiPrefs,private var personal:Boolean,
    startPhrases:Boolean,private val paste:(String)->Unit,private val systemPaste:()->Unit,
    private val edit:()->Unit,private val manage:()->Unit,private val newPhrase:()->Unit,private val exit:()->Unit):LinearLayout(context) {
    private val mayRecord=personal
    private val manager=context.getSystemService(ClipboardManager::class.java)
    private val skin=KeyboardSkin(prefs)
    private var batch=0
    private var generation=0
    private var pinnedOnly=false
    private val compact=prefs.flag("clip_compact",false)
    private val font=prefs.number("clip_size",15)
    private val pager=LinearLayout(context)
    private val accent=prefs.color(4)
    private val ink=prefs.color(2)
    private val bar=LinearLayout(context)
    private val tools=LinearLayout(context)
    private val list=ListView(context)
    private var phrases=personal && startPhrases
    private fun insertText(value:String) {
        selection.clear()
        paste(value)
        if(prefs.flag("clip_return",false)) exit() else render()
    }
    private val selection=ClipSelection()
    private fun select(value:String) {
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
        val params=if(rail) LayoutParams(-1,0,1f) else LayoutParams(dp(if(this===tools) 39 else 37),-1)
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
                if(prefs.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
            val order=selection.position(value)
            val selected=order>0
            row.background=skin.toolbar(if(selected) 3 else if(item.pinned) 1 else 8,density,selected || item.pinned)
            val prefix=if(selected) "〔$order〕 " else ""
            row.addView(label(prefix+value.take(180),font,if(selected || item.pinned) accent else ink).apply {
                maxLines=if(compact) 1 else 2
                setOnClickListener { if(selection.size>0) select(value) else insertText(value) }
                setOnLongClickListener { select(value); true }
            },LayoutParams(0,-1,1f))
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
    fun refresh(record:Boolean=true) {
        if(record && mayRecord && (prefs.flag("auto_clips",false) || prefs.flag("remember_clips",false)))
            prefs.capture(manager.incomingTexts())
        confirming=false
        if(!phrases) {
            if(selection.size==0 && (record || batch==0 && list.firstVisiblePosition==0)) { batch=0; resetScroll=true }
            render()
        }
    }
    override fun onDetachedFromWindow() {
        selection.clear()
        generation++
        super.onDetachedFromWindow()
    }
    private fun switchTab(toPhrases:Boolean=false,pins:Boolean=false) {
        selection.clear()
        val leavingPhrases=phrases && !toPhrases
        phrases=toPhrases
        pinnedOnly=pins
        confirming=false
        enabling=false
        batch=0
        resetScroll=true
        if(leavingPhrases) refresh() else render()
    }
    private fun render() {
        val ticket=++generation
        if(!personal || phrases) { drawEntries(0,emptyList()); return }
        prefs.history.read(batch,pinnedOnly) { page,count,items ->
            if(ticket==generation) {
                batch=page
                drawEntries(count,items)
            }
        }
    }
    private fun LinearLayout.heading(title:String,detail:String="",click:(()->Unit)?=null) {
        addView(label(title,14).apply {
            if(detail.isNotEmpty()) {
                text="$title\n$detail"
                textSize=12f
            }
            if(click!=null) setOnClickListener { click() }
        },LayoutParams(0,-1,1f))
    }
    private fun drawEntries(count:Int,history:List<ClipEntry>) {
        pager.removeAllViews()
        pager.visibility=GONE
        bar.removeAllViews()
        tools.removeAllViews()
        if(!personal) {
            bar.icon(R.drawable.ic_clip_back,"返回键盘",click=exit)
            tools.heading("隐私输入 · 历史已隐藏")
            tools.icon(R.drawable.ic_clipboard,"本次显示历史",tone=0) { personal=true; render() }
            empty.text="点此使用系统粘贴"
            empty.setOnClickListener { systemPaste() }
            return
        }
        saved=prefs.phrases
        bar.icon(R.drawable.ic_clipboard,"剪贴历史",!phrases && !pinnedOnly,0) { switchTab() }
        bar.icon(R.drawable.ic_clip_pin,"置顶",!phrases && pinnedOnly,1) { switchTab(pins=true) }
        bar.icon(R.drawable.ic_phrases,"常用语",phrases,2) { switchTab(toPhrases=true) }
        bar.icon(R.drawable.ic_clip_edit,"文本编辑",tone=3,click=edit)
        bar.icon(R.drawable.ic_clip_back,"返回键盘",click=exit)
        if(phrases) {
            entries=saved.map { ClipEntry(it,false) }
            tools.heading("常用语","${saved.size} 条",manage)
            tools.icon(R.drawable.ic_clip_add,"新建常用语",true,click=newPhrase)
            tools.icon(R.drawable.ic_clipboard,"从剪贴板添加",tone=0) {
                val value=manager.safeTextItems().firstOrNull()
                if(value==null || !value.fitsClipboard()) Toast.makeText(context,"请复制不超过 64 KiB 的文本",Toast.LENGTH_SHORT).show()
                else { prefs.phrases=listOf(value)+saved; resetScroll=true; render() }
            }
            tools.icon(R.drawable.ic_baseline_settings_24,"管理常用语",click=manage)
        } else {
            val enabled=prefs.flag("auto_clips",false)
            if(enabling || confirming) {
                val enableRecording=enabling
                tools.heading(if(enableRecording) "收起键盘后也自动保存复制文本？" else "清理未置顶的历史？")
                tools.icon(R.drawable.ic_clip_check,if(enableRecording) "确认开启" else "确认清空",tone=if(enableRecording) 1 else 5) {
                    if(enableRecording!=enabling || (!enableRecording && !confirming)) return@icon
                    if(enableRecording) {
                        prefs.set("auto_clips",true)
                        enabling=false
                        refresh()
                    } else {
                        prefs.history.clearUnpinned()
                        confirming=false
                        render()
                    }
                }
                tools.icon(R.drawable.ic_clip_close,"取消") { enabling=false; confirming=false; render() }
            } else {
                tools.heading(if(pinnedOnly) "置顶" else "历史",if(pinnedOnly) "$count 条" else "$count / ${prefs.clipLimit}",manage)
                if(mayRecord) tools.icon(R.drawable.ic_clip_record,if(enabled) "关闭自动记录" else "开启自动记录",enabled,1) {
                    if(enabled) prefs.set("auto_clips",false) else enabling=true
                    render()
                }
                tools.icon(R.drawable.ic_clipboard,"系统粘贴",tone=0,click=systemPaste)
                if(!enabled) tools.icon(R.drawable.ic_clip_add,"收录系统当前文本",tone=2) {
                    val incoming=manager.incomingTexts().filter { it.fitsClipboard() }
                    if(incoming.isEmpty()) Toast.makeText(context,"没有可收录的新文本",Toast.LENGTH_SHORT).show()
                    else { prefs.history.put(incoming,fromSystem=true); switchTab() }
                }
                if(!pinnedOnly) tools.icon(R.drawable.ic_clip_trash,"清理未置顶历史",tone=5) { confirming=true; render() }
                tools.icon(R.drawable.ic_baseline_settings_24,"剪贴板设置",click=manage)
            }
            if(count>ClipboardStore.PAGE) {
                pager.visibility=VISIBLE
                val last=(count-1)/ClipboardStore.PAGE
                fun turn(page:Int) {
                    if(page !in 0..last) return
                    batch=page
                    resetScroll=true
                    render()
                }
                pager.icon(R.drawable.ic_clip_prev,"上一页") { turn(batch-1) }
                pager.addView(label("${batch+1} / ${last+1}",13,accent).apply {
                    gravity=Gravity.CENTER
                    contentDescription="第 ${batch+1} 页，共 ${last+1} 页，点按回到首页"
                    setOnClickListener { turn(0) }
                },LayoutParams(0,-1,1f))
                pager.icon(R.drawable.ic_clip_next,"下一页") { turn(batch+1) }
            }
            entries=history
        }
        if(selection.size>0) {
            tools.removeAllViews()
            tools.heading("已选 "+selection.size,"按点选顺序")
            tools.addView(label(selection.label,14,accent).apply {
                gravity=Gravity.CENTER
                contentDescription="分隔方式，点按切换换行、空格或连写"
                setOnClickListener { selection.next(); render() }
            },LayoutParams(dp(56),-1))
            tools.addView(label("拼接粘贴",14,accent).apply {
                gravity=Gravity.CENTER
                setOnClickListener {
                    val value=selection.joined()
                    if(!value.fitsClipboard()) Toast.makeText(context,"合计超过 64 KiB，请减少选择",Toast.LENGTH_SHORT).show()
                    else if(value.isNotEmpty()) insertText(value)
                }
            },LayoutParams(dp(82),-1))
            tools.icon(R.drawable.ic_clip_close,"取消多选") { selection.clear(); render() }
        }
        val first=list.firstVisiblePosition
        val top=list.getChildAt(0)?.top ?: 0
        adapter.notifyDataSetChanged()
        if(resetScroll) list.setSelection(0)
        else if(entries.isNotEmpty()) list.setSelectionFromTop(first.coerceIn(0,entries.lastIndex),top)
        resetScroll=false
        empty.text=if(phrases) "点此新建常用语，或在历史中点星标" else if(pinnedOnly) "点历史中的图钉，将内容置顶" else "点此使用系统粘贴"
        empty.setOnClickListener { if(phrases) newPhrase() else if(pinnedOnly) switchTab() else systemPaste() }
    }
    private val empty=label("",14,accent).apply { gravity=Gravity.CENTER }
    init {
        orientation=HORIZONTAL
        background=skin.backdrop()
        setPadding(dp(3),0,dp(3),dp(2))
        bar.orientation=VERTICAL
        addView(bar,LayoutParams(dp(48),-1))
        val content=LinearLayout(context).apply { orientation=VERTICAL }
        addView(content,LayoutParams(0,-1,1f).apply { marginStart=dp(5) })
        tools.background=skin.toolbar(8,density,false)
        content.addView(tools,LayoutParams(-1,dp(44)).apply { bottomMargin=dp(3) })
        list.adapter=adapter
        list.divider=null
        list.dividerHeight=dp(3)
        content.addView(empty,LayoutParams(-1,0,1f))
        list.emptyView=empty
        content.addView(list,LayoutParams(-1,0,1f))
        content.addView(pager,LayoutParams(-1,dp(36)))
        if(phrases) render() else refresh()
    }
}
