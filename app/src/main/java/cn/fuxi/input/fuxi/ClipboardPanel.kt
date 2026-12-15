package cn.fuxi.input.fuxi

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.*

/** Only read the current clip when the user opens this panel or explicitly refreshes it. */
internal class ClipboardPanel(context:Context,private val prefs:FuxiPrefs,private val personal:Boolean,
    private val paste:(String)->Unit,private val systemPaste:()->Unit,private val edit:()->Unit,
    private val exit:()->Unit):LinearLayout(context) {
    private val manager=context.getSystemService(ClipboardManager::class.java)
    private val list=LinearLayout(context).apply { orientation=VERTICAL }
    private val scroll=ScrollView(context)
    private val accent=prefs.color(4)
    private val ink=prefs.color(2)
    private var current=""
    private var sensitive=false
    private var history=if(personal) ClipHistory.read(prefs.string("clip_history","[]")) else ClipHistory()
    private var confirming=false
    private fun dp(n:Int)=(resources.displayMetrics.density*n+.5f).toInt()
    private fun tile(color:Int)=GradientDrawable().apply { setColor(color); cornerRadius=dp(10).toFloat() }
    private fun label(s:String,size:Int=14,color:Int=ink)=TextView(context).apply {
        text=s
        textSize=size.toFloat()
        setTextColor(color)
        gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(8),0,dp(8),0)
        maxLines=2
        ellipsize=TextUtils.TruncateAt.END
    }
    private fun LinearLayout.control(title:String,weight:Float=1f,active:Boolean=false,click:()->Unit) {
        addView(label(title,13,if(active) accent else ink).apply {
            background=tile(if(active) prefs.color(3) else prefs.color(1))
            gravity=Gravity.CENTER
            setPadding(0,0,0,0)
            setSingleLine()
            setOnClickListener {
                if(prefs.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                click()
            }
        },LayoutParams(0,-1,weight).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
    }
    private fun row(block:LinearLayout.()->Unit) {
        list.addView(LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            background=tile(prefs.color(1))
            block()
        },LayoutParams(-1,dp(52)).apply { setMargins(dp(4),dp(2),dp(4),dp(2)) })
    }
    private fun save(value:ClipHistory) {
        if(!personal) return
        history=value
        prefs.set("clip_history",history.encode())
        confirming=false
        drawItems()
    }
    private fun refresh() {
        current=""
        sensitive=false
        confirming=false
        if(personal) try {
            val clip=manager.primaryClip
            if(clip!=null && clip.itemCount>0) {
                sensitive=Build.VERSION.SDK_INT>=24 &&
                    clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE",false)==true
                if(!sensitive) current=clip.getItemAt(0).text?.toString().orEmpty()
            }
        } catch(_:SecurityException) { sensitive=true }
        if(personal && prefs.flag("remember_clips",false) && current.isNotBlank()) save(history.add(current))
        else drawItems()
        scroll.scrollTo(0,0)
    }
    private fun drawItems() {
        list.removeAllViews()
        val hidden=!personal || sensitive
        row {
            val title=when {
                hidden -> "内容已隐藏，点此粘贴"
                current.isEmpty() -> "无文本预览，尝试系统粘贴"
                else -> current.take(180)
            }
            addView(label(title,15,accent).apply {
                setOnClickListener { if(current.isEmpty()) systemPaste() else paste(current) }
            },LayoutParams(0,-1,4f))
            if(!hidden && current.isNotBlank() && current.length<=4096 && history.items.none { it.text==current })
                control("收藏",1.1f,true) { save(history.add(current,true)) }
        }
        if(!personal) return
        val tools=LinearLayout(context).apply {
            val enabled=prefs.flag("remember_clips",false)
            control(if(enabled) "打开时保存 ✓" else "打开时保存",1.6f,enabled) {
                prefs.set("remember_clips",!enabled)
                if(!enabled) save(history.add(current)) else drawItems()
            }
            addView(label("${history.items.size} / 30",13).apply { gravity=Gravity.CENTER },LayoutParams(0,-1,1f))
            control(if(confirming) "确认清空" else "清空本地",1.2f,confirming) {
                if(confirming) save(ClipHistory()) else { confirming=true; drawItems() }
            }
        }
        list.addView(tools,LayoutParams(-1,dp(39)))
        if(history.items.isEmpty()) list.addView(label("点文本粘贴，收藏后可反复使用。仅保存在本机。",13),LayoutParams(-1,dp(48)))
        history.items.forEach { item ->
            row {
                addView(label(item.text.take(180),15).apply { setOnClickListener { paste(item.text) } },LayoutParams(0,-1,4f))
                control(if(item.pinned) "取消置顶" else "置顶",1.35f,item.pinned) {
                    save(history.add(item.text,!item.pinned))
                }
                control("删除",.9f) { save(history.remove(item.text)) }
            }
        }
    }
    init {
        orientation=VERTICAL
        background=tile(prefs.color(0))
        val bar=LinearLayout(context).apply {
            addView(label("剪贴板",17,accent).apply { typeface=Typeface.DEFAULT_BOLD },LayoutParams(0,-1,1.7f))
            control("刷新") { refresh() }
            control("编辑") { edit() }
            control("返回",active=true) { exit() }
        }
        addView(bar,LayoutParams(-1,dp(42)))
        scroll.addView(list)
        addView(scroll,LayoutParams(-1,0,1f))
        refresh()
    }
}
