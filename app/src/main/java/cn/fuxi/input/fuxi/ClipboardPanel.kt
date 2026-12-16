package cn.fuxi.input.fuxi

import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.*

// Never resolve URIs or coerce non-text data. This also handles multi-item clips.
internal fun ClipboardManager.safeTextItems():List<String> = try {
    val clip=primaryClip
    if(clip==null || Build.VERSION.SDK_INT>=24 &&
        clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE",false)==true) emptyList()
    else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }.filter { it.isNotBlank() }
} catch(_:SecurityException) { emptyList() }

internal class ClipboardPanel(context:Context,private val prefs:FuxiPrefs,private val personal:Boolean,
    startPhrases:Boolean,private val paste:(String)->Unit,private val systemPaste:()->Unit,
    private val edit:()->Unit,private val manage:()->Unit,private val newPhrase:()->Unit,private val exit:()->Unit):LinearLayout(context) {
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
    private var current=""
    private var confirming=false
    private var enabling=false
    private var entries=emptyList<ClipEntry>()
    private var saved=emptyList<String>()
    private fun dp(n:Int)=(resources.displayMetrics.density*n+.5f).toInt()
    private fun tile(color:Int)=GradientDrawable().apply { setColor(color); cornerRadius=dp(11).toFloat() }
    private fun label(s:String,size:Int=14,color:Int=ink)=TextView(context).apply {
        text=s
        textSize=size.toFloat()
        setTextColor(color)
        gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(9),0,dp(9),0)
        maxLines=2
        ellipsize=TextUtils.TruncateAt.END
    }
    private fun LinearLayout.control(title:String,weight:Float=1f,active:Boolean=false,click:()->Unit) {
        addView(label(title,13,if(active) accent else ink).apply {
            background=skin.toolbar(if(active) 1 else 8,resources.displayMetrics.density,active)
            gravity=Gravity.CENTER
            setPadding(0,0,0,0)
            setSingleLine()
            setOnClickListener {
                if(prefs.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                click()
            }
        },LayoutParams(0,-1,weight).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
    }
    private val adapter=object:BaseAdapter() {
        override fun getCount()=entries.size
        override fun getItem(position:Int)=entries[position]
        override fun getItemId(position:Int)=position.toLong()
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
            val item=getItem(position)
            val value=item.text
            val row=(convertView as? LinearLayout) ?: LinearLayout(context).apply {
                layoutParams=AbsListView.LayoutParams(-1,dp(if(compact) maxOf(40,font*2) else maxOf(56,font*3)))
                background=tile(prefs.color(1))
            }
            row.removeAllViews()
            row.background=skin.toolbar(if(item.pinned) 1 else 8,resources.displayMetrics.density,item.pinned)
            row.addView(label(value.take(180),font,if(item.pinned) accent else ink).apply {
                maxLines=if(compact) 1 else 2
                setOnClickListener { paste(value) }
            },LayoutParams(0,-1,4.6f))
            if(phrases) {
                if(position>0) row.control("置顶") { prefs.phrases=listOf(value)+saved; render() }
            } else {
                val favorite=value in saved
                if(value.length<=4096) row.control(if(favorite) "★" else "☆",.85f,favorite) {
                    prefs.phrases=if(favorite) saved-value else listOf(value)+saved
                    render()
                }
                if(value.length<=4096) row.control(if(item.pinned) "取消" else "置顶",1f,item.pinned) {
                    prefs.history.put(listOf(value),!item.pinned)
                    render()
                }
            }
            row.control("删除") {
                if(phrases) prefs.phrases=saved-value else {
                    prefs.history.delete(value)
                    if(current==value) current=""
                }
                render()
            }
            return row
        }
    }
    fun refresh(texts:List<String> = if(personal) manager.safeTextItems() else emptyList(),record:Boolean=true) {
        current=texts.firstOrNull().orEmpty()
        if(record && personal && (prefs.flag("auto_clips",false) || prefs.flag("remember_clips",false))) prefs.capture(texts)
        confirming=false
        if(!phrases) { batch=0; render() }
    }
    override fun onDetachedFromWindow() {
        generation++
        super.onDetachedFromWindow()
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
    private fun drawEntries(count:Int,history:List<ClipEntry>) {
        pager.removeAllViews()
        pager.visibility=GONE
        bar.removeAllViews()
        tools.removeAllViews()
        if(!personal) {
            bar.control("系统粘贴",2f,true,systemPaste)
            bar.control("返回",click=exit)
            tools.addView(label("隐私输入时隐藏剪贴板和常用语。"))
            return
        }
        saved=prefs.phrases
        bar.control("历史",1f,!phrases && !pinnedOnly) { phrases=false; pinnedOnly=false; refresh() }
        bar.control("置顶",1f,!phrases && pinnedOnly) { phrases=false; pinnedOnly=true; refresh() }
        bar.control("常用语",1.25f,phrases) { phrases=true; confirming=false; render() }
        bar.control("编辑",click=edit)
        bar.control("管理",click=manage)
        bar.control("返回",click=exit)
        if(enabling && !phrases) {
            tools.addView(label("键盘收起时也在本机保存复制文本",12),LayoutParams(0,-1,3f))
            tools.control("开启",1f,true) {
                prefs.set("auto_clips",true)
                enabling=false
                refresh()
            }
            tools.control("取消") { enabling=false; render() }
            return
        }
        if(phrases) {
            enabling=false
            entries=saved.map { ClipEntry(it,false) }
            tools.control("＋ 新建常用语",1.6f,true,newPhrase)
            tools.control("从剪贴板添加") {
                val value=manager.safeTextItems().firstOrNull()
                if(value==null || value.length>4096) Toast.makeText(context,"没有可添加的短文本",Toast.LENGTH_SHORT).show()
                else { prefs.phrases=listOf(value)+saved; render() }
            }
        } else {
            val enabled=prefs.flag("auto_clips",false)
            tools.control(if(enabled) "自动记录 ✓" else "开启自动记录",1.6f,enabled) {
                if(enabled) prefs.set("auto_clips",false) else enabling=true
                confirming=false
                render()
            }
            tools.control(if(pinnedOnly) "置顶 $count" else "$count / ${prefs.clipLimit}",1.55f,false,manage)
            tools.control(if(current.isEmpty()) "粘贴" else "刷新") { if(current.isEmpty()) systemPaste() else refresh() }
            if(!pinnedOnly) tools.control(if(confirming) "确认清空" else "清空",1.15f,confirming) {
                if(confirming) { prefs.history.clear(); confirming=false; current="" } else confirming=true
                render()
            }
            if(count>ClipboardStore.PAGE) {
                pager.visibility=VISIBLE
                val last=(count-1)/ClipboardStore.PAGE
                pager.control("上一页") { if(batch>0) { batch--; render() } }
                pager.control("${batch+1} / ${last+1}",1f,true) { batch=0; render() }
                pager.control("下一页") { if(batch<last) { batch++; render() } }
            }
            entries=if(!pinnedOnly && batch==0 && current.isNotEmpty() && history.none { it.text==current }) listOf(ClipEntry(current,false))+history else history
        }
        adapter.notifyDataSetChanged()
        list.setSelection(0)
        empty.text=if(phrases) "点剪贴板里的 ☆，或新建一句常用语" else if(pinnedOnly) "在历史中点「置顶」即可固定常用内容" else "点此使用系统粘贴"
        empty.setOnClickListener { if(phrases) newPhrase() else if(!pinnedOnly) systemPaste() }
    }
    private val empty=label("",14,accent).apply { gravity=Gravity.CENTER }
    init {
        orientation=VERTICAL
        background=skin.backdrop()
        addView(bar,LayoutParams(-1,dp(42)))
        addView(tools,LayoutParams(-1,dp(36)))
        list.adapter=adapter
        list.divider=null
        list.dividerHeight=dp(3)
        addView(empty,LayoutParams(-1,0,1f))
        list.emptyView=empty
        addView(list,LayoutParams(-1,0,1f))
        addView(pager,LayoutParams(-1,dp(34)))
        if(phrases) render() else refresh()
    }
}
