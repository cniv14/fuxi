package cn.fuxi

import android.app.AlertDialog
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import cn.fuxi.input.fuxi.*
import java.io.File
import java.util.*
import kotlinx.coroutines.*

class ControlCenter : ComponentActivity() {
    private val p by lazy { FuxiPrefs(this) }
    private val files by lazy { FuxiFiles(this) }
    private val db by lazy { Profile.get(this) }
    private val titles=listOf("主题","编辑主题","输入方案","词频与学习","打字统计","数据导出","模型推理","英文设置")
    private val notes=listOf("选择主题 导入主题 配色 外观","布局 资源包 皮肤包 H5 背景 权限 玻璃","混输 · Rime 导入与导出","自造词与个人偏好","速度、码长与常用词","打字日志 · 选择样本 · 上屏记录","小模型与内存管理","候选大小写")
    private val ink by lazy { getColor(R.color.center_ink) }
    private val hero by lazy { getColor(R.color.center_hero) }
    private val surface by lazy { getColor(R.color.center_surface) }
    private val muted by lazy { getColor(R.color.center_muted) }
    private val accent by lazy { getColor(R.color.center_accent) }
    private val pale by lazy { getColor(R.color.center_pale) }
    private val danger get()=if(systemNight) 0xffffaca6.toInt() else Color.rgb(166,56,43)
    private lateinit var history:SettingsHistory
    private val page get()=history.page
    private var pendingY:Int?=null
    private var loadingSections=0
    private val position get()=pendingY ?: scroll.scrollY
    private var demo=0
    private var action=""
    private var generation=0
    private var busy=false
    private lateinit var scroll:ScrollView
    private lateinit var body:LinearLayout
    private var search=""
    private var custom=false
    private val timeline=Timeline()
    private var heatTab:Int?=null
    private val microphone=registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        toast(if(granted) "麦克风已授权" else "未授权，请在系统应用权限中允许使用麦克风")
        show()
    }
    private val picker=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val kind=if(action=="mpkg") { val id=result.data?.getStringExtra("liveId").orEmpty()
            if(id.matches(Regex("[0-9a-f-]{36}")))"live/$id" else if(result.data?.getBooleanExtra("panorama",false)==true)"wall_pano" else "wall_in" } else action
        action=""
        val uri=result.data?.data.takeIf { result.resultCode==RESULT_OK }
        when {
            kind=="plugin_apk" && uri!=null -> inspectPlugin(uri)
            kind=="backup_dir" && uri!=null -> chooseDirectory(uri)
            kind=="extra" && uri!=null -> deployImport(uri)
            kind=="extra" -> chooseImport()
            uri!=null && kind=="config_in" -> confirm("用此 ZIP 替换当前设置、方案、词库、模型和常用语？仅导入你信任的伏羲配置包。建议先导出当前配置。") { process(kind,uri) }
            uri!=null && kind=="sync_in" -> confirm("合并自己的同步文件？文件中的忘记操作也会应用到本机。") { process(kind,uri) }
            uri!=null && kind=="skin_in" -> confirm("替换当前外观、布局、按键动作、轮盘和动态资源？仅导入可信皮肤，建议先导出当前皮肤。"){ process(kind,uri) }
            uri!=null && kind.startsWith("live/") -> work("正在应用实时壁纸…"){
                SkinPack.load(this,uri,"wall_in",kind.substringAfter('/'))
            }
            uri!=null -> process(kind,uri)
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        val state=savedInstanceState
        super.onCreate(state)
        if(BuildConfig.UPDATE_ONLY && !BundledData.current(this)){
            toast("Lite 仅用于升级，请先安装并打开 Full 版完成资源准备。")
            finish()
            return
        }
        val start=if(!intent.hasExtra("page") && !p.flag("guide_v4",false)) 8
            else intent.getIntExtra("page",-1).coerceIn(-1,19)
        candidateTab=state?.getInt("candidateTab",0) ?: 0
        history=SettingsHistory(start,state?.getIntArray("navigation"))
        action=state?.getString("action") ?: ""
        token=state?.getString("importId") ?: ""
        if(token.isNotEmpty()) {
            val labels=state?.getStringArrayList("labels").orEmpty()
            state?.getStringArrayList("ids")?.forEachIndexed { i,id -> choices[id]=labels[i] }
            wanted.addAll(state?.getStringArrayList("wanted").orEmpty())
            if(choices.isNotEmpty() && action!="extra") chooseImport()
        }
        scroll=object:ScrollView(this) {
            override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean {
                if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN) pendingY=null
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            isFillViewport=true
            isVerticalScrollBarEnabled=false
            isFocusableInTouchMode=true
        }
        body=column()
        scroll.addView(body,FrameLayout.LayoutParams(-1,-2))
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, ins ->
            val edge=ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(edge.left,edge.top,edge.right,edge.bottom)
            ins
        }
        onBackPressedDispatcher.addCallback(this) { back() }
        show(history.offset)
        if(state==null && page==15 && intent.getBooleanExtra("new_phrase",false)) editPhrase(null)
    }
    override fun onStop() {
        super.onStop()
        if(!busy && action!="backup_dir") ExternalData.schedule(this)
    }
    override fun onResume() {
        super.onResume()
        ProfileSync.schedule(this)
        if(!busy && page in listOf(8,5,17,19)) show()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The system picker is often just an overlay, with no onResume.
        if(hasFocus && page==8 && !busy && ::body.isInitialized) show()
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if(!intent.hasExtra("page") && page in 8..12) return
        go(intent.getIntExtra("page",-1).coerceIn(-1,19))
        if(page==15 && intent.getBooleanExtra("new_phrase",false)) editPhrase(null)
    }
    override fun onSaveInstanceState(outState:Bundle) {
        val state=outState
        state.putInt("candidateTab",candidateTab)
        state.putIntArray("navigation",history.save(position))
        state.putString("action",action)
        state.putString("importId",token)
        state.putStringArrayList("labels",ArrayList(choices.values))
        state.putStringArrayList("ids",ArrayList(choices.keys))
        state.putStringArrayList("wanted",ArrayList(wanted))
        super.onSaveInstanceState(state)
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun tile(color:Int,radius:Int=16)=GradientDrawable().apply {
        cornerRadius=dp(radius).toFloat()
        setColor(color)
    }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun label(value:String,size:Int=15,color:Int=ink,bold:Boolean=false)=TextView(this).apply {
        text=value
        textSize=size.toFloat()
        setTextColor(color)
        if(bold) typeface=Typeface.DEFAULT_BOLD
        gravity=Gravity.CENTER_VERTICAL
        setLineSpacing(dp(2).toFloat(),1f)
    }
    private fun LinearLayout.put(v:View,gap:Int=0,weight:Float=0f) {
        val horizontal=orientation==LinearLayout.HORIZONTAL
        addView(v,LinearLayout.LayoutParams(if(weight>0) 0 else if(horizontal) -2 else -1,-2,weight).apply {
            if(horizontal) marginStart=dp(gap) else topMargin=dp(gap)
        })
    }
    private fun LinearLayout.line(gap:Int=6,block:LinearLayout.()->Unit) {
        put(LinearLayout(this@ControlCenter).apply { gravity=Gravity.CENTER_VERTICAL; block() },gap)
    }
    private fun card(title:String="",color:Int=surface,block:LinearLayout.()->Unit) {
        val c=column().apply {
            background=tile(color,20)
            setPadding(dp(16),dp(14),dp(16),dp(16))
            if(title.isNotEmpty()) put(label(title,17,ink,true),2)
            block()
        }
        body.put(c,12)
    }
    private fun LinearLayout.note(value:String)=put(label(value,13,muted),7)
    private fun chip(value:String,selected:Boolean=false,red:Boolean=false,click:()->Unit)=
        label(value,14,if(selected) surface else if(red) danger else accent,true).apply {
            gravity=Gravity.CENTER
            background=tile(if(selected) accent else if(red) (if(systemNight) 0xff532c32.toInt() else 0xffffebe5.toInt()) else pale,12)
            minHeight=dp(44)
            setPadding(dp(6),dp(6),dp(6),dp(6))
            setOnClickListener { click() }
        }
    private fun LinearLayout.button(value:String,selected:Boolean=false,red:Boolean=false,click:()->Unit) {
        val horizontal=orientation==LinearLayout.HORIZONTAL
        put(chip(value,selected,red,click),if(horizontal && childCount==0) 0 else 7,if(horizontal) 1f else 0f)
    }
    private fun LinearLayout.toggle(title:String,key:String,default:Boolean=true,redraw:Boolean=false) {
        put(Switch(this@ControlCenter).apply {
            text=title
            setTextColor(ink)
            textSize=15f
            minHeight=dp(48)
            isChecked=p.flag(key,default)
            setOnCheckedChangeListener { _,checked ->
                p.set(key,checked)
                if(key=="model_enabled" && !checked) lifecycleScope.launch(Dispatchers.IO) { FuxiEngine.release() }
                if(redraw) show()
            }
        },2)
    }
    private fun LinearLayout.item(title:String,detail:String,click:()->Unit) {
        line(3) {
            minimumHeight=dp(54)
            val icon=when(title){
                "主题","编辑颜色","背景","壁纸" -> R.drawable.ic_baseline_palette_24
                "本地模型","插件管理","添加布局与组件" -> R.drawable.ic_fx_squares
                "AI 服务","AI 工作室" -> R.drawable.ic_fx_spark
                "输入方案","本机布局编辑器","候选栏与操作" -> R.drawable.ic_layout
                "剪贴板与常用语","剪贴板布局" -> R.drawable.ic_clipboard
                "词频与学习","使用引导" -> R.drawable.ic_fx_book
                "打字统计" -> R.drawable.ic_fx_shelf
                "私有云" -> R.drawable.ic_refresh
                "数据导出" -> R.drawable.ic_quick_insert
                "轮盘","键帽与玻璃" -> R.drawable.ic_baseline_settings_24
                else -> 0
            }
            if(icon!=0)addView(ImageView(this@ControlCenter).apply {
                setImageResource(icon)
                setColorFilter(accent)
            },LinearLayout.LayoutParams(dp(22),dp(22)).apply { marginEnd=dp(12) })
            put(column().apply { put(label(title,16,ink,true)); put(label(detail,13,muted),2) },0,1f)
            put(label("›",24,accent),8)
            setOnClickListener { click() }
        }
    }
    private fun toast(value:String)=Toast.makeText(this,value,Toast.LENGTH_LONG).show()
    private fun confirm(title:String,task:()->Unit) {
        AlertDialog.Builder(this).setMessage(title).setNegativeButton("取消",null)
            .setPositiveButton("确定") { _,_ -> task() }.show()
    }
    private fun work(title:String,notify:Boolean=true,task:suspend ()->Unit) {
        if(busy) return
        busy=true
        val dialog=AlertDialog.Builder(this).setView(column().apply {
            setPadding(dp(24),dp(22),dp(24),dp(22))
            put(label(title,16,ink,true))
            put(ProgressBar(this@ControlCenter,null,android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate=true },14)
        }).setCancelable(false).show()
        lifecycleScope.launch {
            try {
                withContext(db.io) { task() }
                if(notify) toast("已完成")
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) { toast("操作失败 · "+(e.message ?: "请检查文件格式")) }
            finally { busy=false; dialog.dismiss(); show() }
        }
    }
    private fun query(target:LinearLayout,task:()->List<List<String>>,render:LinearLayout.(List<List<String>>)->Unit) {
        val token=generation
        loadingSections++
        lifecycleScope.launch {
            val result=withContext(db.io) { task() }
            if(generation==token) {
                target.render(result)
                loadingSections--
                restorePosition()
            }
        }
    }
    private fun go(next:Int) {
        history.open(next,position)
        navigate()
    }
    private fun back() {
        if(page in 9..12) { go(page-1); return }
        if(history.back()) navigate() else finish()
    }
    private fun navigate() {
        currentFocus?.let {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken,0)
            it.clearFocus()
        }
        scroll.requestFocus()
        show(history.offset)
    }
    // A short first layout can clamp scrollY before the database sections arrive.
    private fun restorePosition() {
        val frame=generation
        scroll.doOnPreDraw {
            if(frame==generation) pendingY?.let { y ->
                scroll.scrollTo(0,y)
                if(loadingSections==0) pendingY=null
            }
        }
    }
    private var closeStudio:(()->Unit)?=null
    override fun onDestroy(){
        closeStudio?.invoke()
        closeStudio=null
        super.onDestroy()
    }
    private fun show(y:Int=position) {
        closeStudio?.invoke()
        closeStudio=null
        generation++
        loadingSections=0
        pendingY=y
        body.removeAllViews()
        val margin=maxOf(dp(16),(resources.displayMetrics.widthPixels-dp(680))/2)
        body.setPadding(margin,dp(14),margin,dp(32))
        if(page in titles.indices) body.line(0) {
            put(chip(" ‹ 返回 ") { back() })
            put(label(titles[page],22,ink,true),14,1f)
            put(label("自动保存",12,muted))
        }
        when(page) {
            0 -> interfacePicker()
            1 -> editInterface()
            25 -> themeConfig()
            26 -> studioPage()
            in 20..24 -> {
                body.line(0){
                    put(chip(" ‹ 返回 "){ back() })
                    put(label(listOf("壁纸","键帽与玻璃","编辑配色","轮盘","主题组件")[page-20],21,ink,true),12,1f)
                }
                appearance()
            }
            19 -> pluginCenter()
            18 -> writingSettings()
            17 -> externalSettings()
            16 -> syncSettings()
            15 -> clipboardSettings()
            14 -> {
                body.line(0) { put(chip(" ‹ 返回 ") { back() });put(label("模型推理",22,ink,true),14,1f) }
                models()
            }
            13 -> {
                body.line(0) {
                    put(chip(" ‹ 返回 ") { back() })
                    put(label("候选栏设置",22,ink,true),14,1f)
                    put(label("自动保存",12,muted))
                }
                appearance()
            }
            2 -> schemes()
            3 -> learning()
            4 -> statistics()
            5 -> samples()
            6 -> models()
            7 -> english()
            in 8..12 -> guide(page-8)
            else -> home()
        }
        restorePosition()
    }
    private fun findSetting() {
        val pages=titles.indices.map { i -> Triple(titles[i],notes[i],i) }+listOf(
            Triple("主题 · 轮盘","轮盘 位置 配色 长按",23),
            Triple("候选栏设置","滑行 纠错 拼字 拖键 分词 画手势 圆形 三角形 方框 动效 单双列 编码",13),
            Triple("候选栏设置","字体与布局 候选设置 滑动 灵敏度 振动 震动 标点 符号 全半角 高度 边距",13),
            Triple("输入方案","拼音 五笔 双拼 自然码 纯血 导入 ZIP 反查 全码",2),
            Triple("主题","经典 极简模式 暗夜模式 完整模式",0),
            Triple("自定义键盘","工具栏 背景图 按键 九宫格 编辑 预设",1),
            Triple("插件管理","插件 APK 安装 更新 卸载 壁纸 MPKG 语音",19),
            Triple("键帽与玻璃","键帽 无边框 文字加粗 粗体 实时反色 十字光标",21),
            Triple("主题组件","H5 MP4 皮肤包 联网 图案 权限",24),
            Triple("编辑配色","调色盘 日夜 配色 渐变",22),Triple("键盘壁纸","背景 壁纸",20),
            Triple("AI 服务","云候选 默认密钥 工作室 润色 语音 听写 DeepSeek 千问 豆包 风格 提示词 离线 插件",18),
            Triple("剪贴板与常用语","剪切板 复制 粘贴 置顶 历史",15),
            Triple("私有云同步","服务器 登录 密钥 连接检测 账号 密码 同步词库",16),
            Triple("外部数据目录","配置 ZIP 导入 导出 备份 迁移 恢复",17),
            Triple("模型推理","预测 N-gram Transformer 本地模型 云端候选 API 大模型 千问 DeepSeek",6),
            Triple("词频与学习","个人词库 隐私 自造词",3),
            Triple("打字统计","按键 热力图 频率",4),
            Triple("数据导出","清理 清空 日志 上限",5),
            Triple("使用引导","启用 试打 切换",8)
        )
        val container=column().apply { setPadding(dp(18),dp(6),dp(18),0) }
        val query=EditText(this).apply {
            setSingleLine()
            hint="搜索设置，例如 主题、备份、振动"
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or 0x1000000
            isSaveEnabled=false
        }
        val results=ListView(this)
        container.addView(query)
        container.addView(results,LinearLayout.LayoutParams(-1,dp(260)))
        val dialog=AlertDialog.Builder(this).setView(container).setNegativeButton("关闭",null).create()
        fun update() {
            val terms=query.text.toString().trim().split(Regex("\\s+"))
            val matches=pages.filter { it.third!=23 || ThemeParts.wheel(this) }.filter { (title,detail,_) -> terms.all { (title+detail).contains(it,true) } }.distinctBy { it.third }
            results.adapter=ArrayAdapter(this,android.R.layout.simple_list_item_1,matches.map { it.first }.ifEmpty { listOf("没有匹配项，试试其他关键词") })
            fun open(index:Int) {
                val target=matches.getOrNull(index)?.third ?: return
                dialog.dismiss()
                if(target==13) candidateTab=when {
                    terms.any { it.contains("轮盘") || it.contains("分词") } -> 3
                    terms.any { it.contains("滑") || it.contains("拼字") || it.contains("拖键") || it.contains("手势") || it.contains("振动") || it.contains("纠错") } -> 2
                    terms.any { it.contains("高度") || it.contains("标点") || it.contains("动效") } -> 1
                    else -> 0
                }
                go(target)
            }
            results.setOnItemClickListener { _,_,index,_ -> open(index) }
            query.setOnEditorActionListener { _,_,_ -> open(0); true }
        }
        query.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
            override fun afterTextChanged(s:android.text.Editable?) { update() }
        })
        update()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        query.requestFocus()
    }

    private fun home() {
        card(color=hero) {
            line(0) {
                addView(ImageView(this@ControlCenter).apply { setImageResource(R.drawable.fuxi_mark) },
                    LinearLayout.LayoutParams(dp(58),dp(58)))
                put(column().apply {
                    put(label("伏羲输入法",26,Color.WHITE,true))
                    put(label("RIME    /    "+p.chosen(files.modes()).caption(),13,getColor(R.color.center_subtitle)),3)
                },14,1f)
            }
            put(chip("搜索设置…") { findSetting() }.apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_fx_search,0,0,0)
                compoundDrawableTintList=android.content.res.ColorStateList.valueOf(accent)
                setPadding(dp(14),dp(6),dp(14),dp(6))
            },14)
            line(12) {
                button("启用输入法") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                button("切换到伏羲输入法",true) { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            }
        }
        card("输入与智能") {
            item("输入方案","方案管理 · 编码反查 · 模型推理") { go(2) }
            item("本地模型","选择模型 · GPU 加速 · 导入个人模型") { go(14) }
            item("AI 服务","语音 · 润色 · 云候选 · 主题工作室") { go(18) }
        }
        card("键盘与外观") {
            item("主题",InterfaceState.title(this@ControlCenter)+" · 选择、导入或编辑") { go(0) }
            item("插件管理","安装与检查 · 动态壁纸 · 离线语音") { go(19) }
            item("剪贴板与常用语","侧栏布局 · 历史上限 ${p.clipLimit} 条") { go(15) }
        }
        card("数据与同步") {
            item("词频与学习",notes[3]) { go(3) }
            item("打字统计",notes[4]) { go(4) }
            item("私有云","词库同步 · 剪贴板与常用语备份") { go(16) }
            item("数据导出","导入导出 · 每日备份 · 日志") { go(5) }
        }
        card("快速上手") {
            item("使用引导","启用、选方案、试打和手势") { go(8) }
            put(EditText(this@ControlCenter).apply { hint="在这里试打 · nihao 或 wqvb"; textSize=16f; setSingleLine() })
        }
        val dataStatus=label("",13,muted).apply { gravity=Gravity.CENTER }
        body.put(dataStatus,14)
        if(BuildConfig.UPDATE_ONLY)dataStatus.text="Lite  ·  正在使用已保存的资源"
        else {
            dataStatus.text="Full  ·  正在准备资源，完成后可用 Lite 更新"
            lifecycleScope.launch {
                val ok=withContext(Dispatchers.IO){runCatching { BundledData.install(applicationContext); BundledData.current(applicationContext) }.getOrDefault(false)}
                dataStatus.text=if(ok)"Full  ·  资源已就绪，可使用 Lite 更新" else "资源保存失败，请检查存储空间后重新打开 Full"
            }
        }
        val network=if(p.pure) "纯血 Rime" else if(p.flag("cloud_on",false)) "已开启云端候选" else "本地输入"
        body.put(label("伏羲输入法   ${packageManager.getPackageInfo(packageName,0).versionName}   ·   cn.fuxi   ·   $network",12,muted).apply { gravity=Gravity.CENTER },20)
    }

    private var token=""
    private var choices=linkedMapOf<String,String>()
    private val wanted=linkedSetOf<String>()
    private fun discardImport() {
        val old=token
        token=""
        wanted.clear()
        choices.clear()
        if(old.isNotEmpty()) lifecycleScope.launch(Dispatchers.IO) { files.session(old).deleteRecursively() }
    }
    private fun chooseImport() {
        val ids=choices.keys.toList()
        val labels=choices.map { it.value+"  ·  "+it.key }.toTypedArray()
        val dialog=AlertDialog.Builder(this).setTitle("选择要导入的方案")
            .setMultiChoiceItems(labels,BooleanArray(ids.size) { ids[it] in wanted }) { _,i,on ->
                if(on) wanted.add(ids[i]) else wanted.remove(ids[i])
            }
            .setOnCancelListener { discardImport() }
            .setNegativeButton("取消") { _,_ -> discardImport() }
            .setPositiveButton("导入并补齐依赖",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(wanted.isEmpty()) toast("请至少勾选一个方案")
            else {
                dialog.dismiss()
                deployImport()
            }
        }
    }
    private fun deployImport(extra:Uri?=null) {
        val selected=wanted.toList()
        val current=token
        work("正在查找依赖并部署…",false) {
            try {
                if(extra!=null) files.unpack(current,extra,true)
                val missing=files.install(current,selected)
                withContext(Dispatchers.Main) {
                    if(missing.isEmpty()) {
                        val names=selected.mapNotNull { choices[it] }
                        token=""
                        wanted.clear()
                        choices.clear()
                        AlertDialog.Builder(this@ControlCenter).setTitle("已导入 ${names.size} 个方案")
                            .setMessage(names.joinToString("、")+"\n\n所需依赖已随方案安装。请在列表中勾选启用。")
                            .setPositiveButton("知道了",null).show()
                    } else {
                        AlertDialog.Builder(this@ControlCenter).setTitle("缺少 ${missing.size} 个依赖")
                            .setMessage(missing.joinToString("\n")+"\n\n请选择包含这些文件的 ZIP。已保留本次勾选。")
                            .setPositiveButton("补充 ZIP") { _,_ -> pick("extra") }
                            .setNeutralButton("重新选择") { _,_ -> chooseImport() }
                            .setNegativeButton("取消") { _,_ -> discardImport() }
                            .setOnCancelListener { chooseImport() }.show()
                    }
                }
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) {
                withContext(Dispatchers.Main) { chooseImport() }
                throw e
            }
        }
    }

    private fun pick(kind:String,title:String?=null) {
        action=kind
        picker.launch(Intent(if(title==null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type=when {
                title==null -> "*/*"
                title.endsWith(".json") -> "application/json"
                title.endsWith(".zip") -> "application/zip"
                title.endsWith(".tsv") -> "text/tab-separated-values"
                else -> "application/octet-stream"
            }
            if(kind=="import" || kind=="extra") putExtra(Intent.EXTRA_MIME_TYPES,
                arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))
            if(title!=null) putExtra(Intent.EXTRA_TITLE,title)
        })
    }
    private fun process(kind:String,uri:Uri):Unit=work(when(kind) {
        "pack_in" -> "正在校验主题…"
        "skin_in","wall_in","wall_folder","wall_pano" -> "正在校验动态资源…"
        "config_in" -> "正在校验并恢复配置…"
        "import" -> "正在识别 ZIP 中的方案…"
        "model","predictor","fxlm" -> "正在验证模型…"
        "theme_in" -> "正在检查配色…"
        "sync_in","sync_dir" -> "正在合并个人词库…"
        else -> "正在导出…"
    },kind!="import" && kind!="pack_in") {
        when(kind) {
            "polar_out" -> ResourcePacks.export(this,uri,portable=true)
            "pack_out" -> ResourcePacks.export(this,uri)
            "pack_in" -> {
                try {
                    val result=ResourcePacks.install(this,uri)
                    val installed=ResourcePacks.installed(this).first { it.name==result.substringBefore(" · ") }
                    val theme=ResourcePacks.read(installed)
                    InterfaceState.select(this,theme)
                    withContext(Dispatchers.Main){
                        go(1)
                        val summary=(theme.parts+listOfNotNull(
                            if(theme.themes.isNotEmpty())"配色 × "+theme.themes.size else null,
                            if(theme.appearance.isNotEmpty())"外观" else null,
                            if(theme.wheel)"轮盘" else null,
                            if(theme.media!=null)"通用媒体" else null,
                            if(theme.feedback.motions!=null)"动效列表" else null,
                            if(theme.feedback.taps!=null)"振动列表" else null
                        )).joinToString("、")
                        if(theme.media!=null || theme.wall?.document!=null || theme.wall?.studio!=null || theme.keyHtml!=null)
                            AlertDialog.Builder(this@ControlCenter).setTitle("已选用 · "+theme.title)
                                .setMessage(summary+"\n\n主题可能包含本地网页、声音或脚本。不要启用不可信内容。交互可能暴露操作时序，联网会向指定站点暴露 IP。导入不会授予这些权限，未支持的脚本不会执行。")
                                .setPositiveButton("查看配置"){_,_->go(25)}.setNegativeButton("稍后",null).show()
                        else toast(result+" · "+summary)
                    }
                }catch(_:LegacySkinFound){
                    withContext(Dispatchers.Main){
                        confirm("识别到旧版皮肤 ZIP。此格式不能并存，导入将替换本机皮肤、布局、按键和轮盘。已备份并确认继续？"){
                            process("skin_in",uri)
                        }
                    }
                }
            }
            "skin_out" -> SkinPack.export(this,uri)
            "skin_in" -> {
                SkinPack.load(this,uri,kind)
                InterfaceState.select(this,null,legacy=true)
            }
            "wall_in","wall_folder","wall_pano" -> SkinPack.load(this,uri,kind)
            "config_in","config_out" -> ExternalData(this).config(uri,kind=="config_out")
            "scheme_send","scheme_get" -> PrivateSync(this).scheme(uri,kind=="scheme_send")
            "sync_dir" -> ProfileSync.connect(this,uri)
            "sync_in","sync_out" -> ProfileSync.transfer(this,uri,kind=="sync_out")
            "theme_in" -> {
                val bytes=ByteArray(65537)
                var total=0
                contentResolver.openInputStream(uri)!!.use { input ->
                    while(total<bytes.size) {
                        val n=input.read(bytes,total,bytes.size-total)
                        if(n<=0) break
                        total+=n
                    }
                }
                require(total<bytes.size) { "配色文件不能超过 64 KB" }
                val spec=ThemeSpec.decode(String(bytes,0,total,Charsets.UTF_8))
                p.set(p.themeKey("previous_theme"),p.theme().encode())
                InterfaceState.customize(this,p.night,spec.colors.withIndex().associate { it.index to it.value })
                p.set(p.themeKey("gradient"),spec.depth)
            }
            "theme_out" -> contentResolver.openOutputStream(uri,"wt")!!.bufferedWriter().use { it.write(p.theme().encode()) }
            "import" -> {
                val current=UUID.randomUUID().toString()
                val ids=files.unpack(current,uri,false)
                withContext(Dispatchers.Main) {
                    token=current
                    choices=LinkedHashMap(ids)
                    wanted.clear()
                    if(ids.size==1) wanted.addAll(ids.keys)
                    chooseImport()
                }
            }
            "fxlm" -> {
                val folder=files.langDir.apply{mkdirs()}
                val tmp=File.createTempFile("lang-",".part",folder)
                try {
                    contentResolver.openInputStream(uri)!!.use { input ->
                        tmp.outputStream().buffered().use { out ->
                            val buf=ByteArray(65536)
                            var total=0
                            while(true){
                                val n=input.read(buf)
                                if(n<0)break
                                total+=n
                                require(total<=512*1024*1024){"超过 512 MiB"}
                                out.write(buf,0,n)
                            }
                        }
                    }
                    OfflineLM.verify(tmp)
                    val stem=files.name(uri).substringBeforeLast('.').filter{it.isLetterOrDigit() || it in "-_."}.take(60).trim('.').ifEmpty{"FuxiLang"}
                    val file=File(folder,"$stem.fxlm").takeUnless{it.exists()} ?: File(folder,stem+"-"+UUID.randomUUID().toString().take(6)+".fxlm")
                    check(tmp.renameTo(file))
                    p.set("lang_file",file.name)
                    if(!p.localLang)p.set("predict_mode","offline")
                    p.set("next_enabled",true)
                    p.set("model_enabled",true)
                } finally { tmp.delete() }
            }
            "model","predictor" -> {
                val predict=kind=="predictor"
                val folder=if(predict) files.predictors else files.models
                folder.mkdirs()
                val name=files.name(uri).substringBeforeLast('.').filter { it.isLetterOrDigit() || it in "_.-" }.take(48)
                val stem=name.trim('.').ifBlank { "Fuxi" }
                val file=File(folder,"$stem.bin").takeUnless{it.exists()} ?: File(folder,stem+"-"+UUID.randomUUID().toString().take(6)+".bin")
                val tmp=File.createTempFile("model-", ".part",folder)
                try {
                    if(predict){
                        contentResolver.openInputStream(uri)!!.buffered().use { NextTransformer.stage(it,tmp) }
                    } else {
                        val bytes=contentResolver.openInputStream(uri)!!.buffered().use { input ->
                            input.mark(4)
                            val binary=input.read()==70 && input.read()==88
                            input.reset()
                            if(!binary)Checkpoint.convert(input) else {
                                val out=java.io.ByteArrayOutputStream()
                                val buffer=ByteArray(65536)
                                while(true){
                                    val count=input.read(buffer)
                                    if(count<0)break
                                    require(out.size()+count <= 64*1024*1024)
                                    out.write(buffer,0,count)
                                }
                                out.toByteArray()
                            }
                        }
                        Student(bytes)
                        tmp.writeBytes(bytes)
                    }
                    check(!file.exists() && tmp.renameTo(file)) { "模型保存失败" }
                } finally { tmp.delete() }
                (if(predict) ModelFiles.predictors else ModelFiles.ranking).changed()
                if(predict)p.set("predict_mode","shared")
                p.set(if(predict) "next_model" else "model",file.name)
                p.set(if(predict) "next_enabled" else "model_enabled",true)
            }
            else -> contentResolver.openOutputStream(uri,"wt")!!.use {
                if(kind.startsWith("scheme/")) files.export(files.modes().first { m -> m.key==kind.removePrefix("scheme/") },it)
                else db.export(kind,it)
            }
        }
    }
    private fun LinearLayout.slider(title:String,key:String,start:Int,end:Int,initial:Int) {
        val value=p.number(key,initial)
        val showValue=label("$title    $value",15,ink,true)
        put(showValue,16)
        val field=EditText(this@ControlCenter).apply {
            inputType=android.text.InputType.TYPE_CLASS_NUMBER
            if(start<0) inputType=inputType or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(value.toString())
            selectAll()
        }
        showValue.setOnClickListener {
            (field.parent as? android.view.ViewGroup)?.removeView(field)
            AlertDialog.Builder(this@ControlCenter).setTitle("$title   $start – $end").setView(field)
                .setNegativeButton("取消",null).setPositiveButton("确定") { _,_ ->
                    field.text.toString().toIntOrNull()?.let { p.set(key,it.coerceIn(start,end)); show() }
                }.show()
        }
        put(SeekBar(this@ControlCenter).apply {
            max=end-start
            progress=value-start
            minimumHeight=dp(48)
            contentDescription=showValue.text
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                private var dragging=false
                override fun onStartTrackingTouch(bar:SeekBar) { dragging=true }
                override fun onProgressChanged(bar:SeekBar,n:Int,fromUser:Boolean) {
                    showValue.text="$title    ${start+n}"
                    bar.contentDescription=showValue.text
                    // TalkBack and D-pad adjustments never receive onStopTrackingTouch.
                    if(fromUser && !dragging) p.set(key,start+n)
                }
                override fun onStopTrackingTouch(bar:SeekBar) {
                    dragging=false
                    p.set(key,start+bar.progress)
                    show()
                }
            })
        },4)
    }
    private fun editCandidateWheel() {
        val items=p.wordWheel.toMutableList()
        fun menu() {
            val labels=items.mapIndexed { n,a -> "${n+1}    ${a.title}" }+
                WordAction.entries.filterNot { it in items }.map { "＋ "+it.title }
            val missing=WordAction.entries.filterNot { it in items }
            AlertDialog.Builder(this).setTitle("按顺时针排列 · 点选修改")
                .setItems(labels.toTypedArray()) { _,i ->
                    if(i>=items.size) { items.add(missing[i-items.size]); menu() }
                    else AlertDialog.Builder(this).setTitle(items[i].title)
                        .setItems(arrayOf("移到首位","与下一项交换","隐藏")) { _,action ->
                            when(action) {
                                0 -> items.add(0,items.removeAt(i))
                                1 -> java.util.Collections.swap(items,i,(i+1)%items.size)
                                2 -> if(items.size>2) items.removeAt(i) else toast("至少保留两个操作")
                            }
                            menu()
                        }.setNegativeButton("返回") { _,_ -> menu() }.show()
                }.setPositiveButton("应用") { _,_ -> p.set("word_wheel",items.joinToString(",") { it.name }); show() }
                .setNeutralButton("恢复默认") { _,_ -> p.set("word_wheel",""); show() }
                .setNegativeButton("取消",null).show()
        }
        menu()
    }
    private var candidateTab=0
    private val classic get()=!p.flag("minimal_keyboard",false) && InterfaceState.owner(this)==null

    private fun LinearLayout.tool(icon:Int,title:String,action:()->Unit){
        addView(ImageButton(this@ControlCenter).apply {
            contentDescription=title
            if(android.os.Build.VERSION.SDK_INT>=26)tooltipText=title
            setImageResource(icon)
            setColorFilter(ink)
            setBackgroundResource(android.R.drawable.list_selector_background)
            setOnClickListener { action() }
        },LinearLayout.LayoutParams(dp(48),dp(48)))
    }

    private fun LinearLayout.builtInThemes(){
        val builtin=InterfaceState.owner(this@ControlCenter)==null && !InterfaceState.mixed(this@ControlCenter)
        line {
            listOf("经典","极简").forEachIndexed { index,title ->
                val simple=index==1
                val selected=builtin && simple==p.flag("minimal_keyboard",false)
                button((if(selected)"✓  " else "")+title,selected){
                    if(!selected)InterfaceState.select(this@ControlCenter,null,minimal=simple)
                    show()
                }
            }
        }
    }
    private fun interfacePicker(){
        val ctx=this
        val owner=InterfaceState.owner(this)
        val simple=p.flag("minimal_keyboard",false)
        val installed=ResourcePacks.installed(this)
        body.line {
            put(label("主题库",18,ink,true),0,1f)
            tool(R.drawable.ic_clip_add,"导入主题"){ pick("pack_in") }
        }
        val custom=owner==null && InterfaceState.mixed(this)
        if(custom)body.line {
            put(label("✓  自定义组合",16,ink,true),0,1f)
            tool(R.drawable.ic_clip_edit,"编辑当前组合"){go(1)}
            tool(R.drawable.ic_baseline_settings_24,"配置当前组合"){go(25)}
        }
        fun row(title:String,dir:File?,minimal:Boolean){
            val selected=!custom && dir?.name==owner && (dir!=null || simple==minimal)
            var colors=InterfaceState.builtins[if(minimal)1 else 0].day
            var keys=listOf(10,9,9,5)
            val thumb=object:View(ctx){
                val brush=Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas:Canvas){
                    val w=width.toFloat();val h=height.toFloat()
                    brush.color=colors[0]
                    canvas.drawRoundRect(0f,0f,w,h,dp(8).toFloat(),dp(8).toFloat(),brush)
                    val unit=(h-dp(9))/keys.size
                    keys.forEachIndexed { y,n ->
                        val cell=(w-dp(6))/n
                        repeat(n){ x ->
                            val left=dp(3)+x*cell;val top=dp(6)+y*unit
                            brush.color=if(x==n-1 && y==keys.lastIndex)colors[4] else ColorUtils.blendARGB(colors[0],colors[2],if(minimal).25f else .45f)
                            canvas.drawRoundRect(left,top,left+cell-dp(1),top+unit-dp(1),dp(1).toFloat(),dp(1).toFloat(),brush)
                        }
                    }
                }
            }
            val token=generation
            if(dir!=null)lifecycleScope.launch {
                val pack=withContext(Dispatchers.IO){runCatching { ResourcePacks.read(dir) }.getOrNull()}
                if(token==generation && pack!=null){
                    colors=pack.themes.find { it.name==pack.defaultTheme }?.day ?: colors
                    pack.pages["布局"]?.let { keys=it.rows.map { r->r.keys.size } }
                    thumb.invalidate()
                }
            }
            fun open(target:Int){
                if(selected){if(target==0)show() else go(target);return}
                if(dir==null){
                    InterfaceState.select(ctx,null,minimal=minimal)
                    if(target==0)show() else go(target)
                }else work("正在打开主题…",false){
                    val pack=ResourcePacks.read(dir)
                    InterfaceState.select(this@ControlCenter,pack)
                    if(target!=0)withContext(Dispatchers.Main){go(target)}
                }
            }
            body.line(9){
                background=tile(if(selected)ColorUtils.blendARGB(surface,accent,.11f) else surface,16)
                setPadding(dp(12),dp(12),dp(4),dp(12))
                addView(thumb,LinearLayout.LayoutParams(dp(72),dp(44)))
                put(column().apply {
                    put(label(title,16,ink,true).apply { maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END })
                    put(label(if(selected)"✓  使用中" else if(dir==null)"内置" else "已导入",12,if(selected)accent else muted),2)
                },10,1f)
                tool(R.drawable.ic_clip_edit,"编辑 · "+title){open(1)}
                tool(R.drawable.ic_baseline_settings_24,"设置 · "+title){open(25)}
                setOnClickListener { open(0) }
            }
        }
        row("经典",null,false)
        row("极简",null,true)
        for(dir in installed)row(ResourcePacks.displayName(this,dir.name),dir,false)
        body.note("点主题切换。右侧可直接切换并编辑或配置对应主题。")
    }

    private fun themeConfig(){
        body.line { put(chip(" ‹ 返回 "){back()});put(label("配置 · "+InterfaceState.title(this@ControlCenter),20,ink,true),10,1f) }
        val owner=InterfaceState.owner(this)
        val installed=ResourcePacks.installed(this)
        val menu=column()
        val (own,base)=ResourcePacks.feedback(this)
        val override=owner!=null && p.flag("theme/$owner/use_default_feedback",false)
        val resolved=if(override)base else own.inherit(base)
        fun source(custom:Boolean)=if(override)"已恢复内置包" else if(custom)"主题自定义" else if(owner==null)"内置包" else "继承内置包"
        card("振动手感 · 全局"){
            val enabled=p.flag("haptics")
            val custom=p.flag("tap_custom",false)
            fun choose(on:Boolean,manual:Boolean,tap:TapRecipe?=null){
                val edit=p.store.edit().putBoolean("haptics",on).putBoolean("tap_custom",manual)
                if(tap!=null)edit.putInt("tap_ms",tap.ms).putInt("tap_strength",tap.strength)
                edit.apply()
                show()
            }
            line {
                button("关闭",!enabled){choose(false,false)}
                button("系统默认",enabled && !custom){choose(true,false)}
                button("自定义",enabled && custom){choose(true,true)}
            }
            if(enabled && custom){
                val taps=resolved.taps.orEmpty()
                note("建议来自"+source(own.taps!=null)+if(taps.isEmpty())" · 无预设" else " · 点选后应用到所有主题")
                if(taps.isNotEmpty())line {
                    for(tap in taps)button(tap.name,p.number("tap_ms",12)==tap.ms && p.number("tap_strength",55)==tap.strength){
                        choose(true,true,tap)
                    }
                }
                slider("强度（%）","tap_strength",1,100,55)
                slider("时长（毫秒）","tap_ms",4,40,12)
                note("滑动刻度较轻，长按较强。遵循系统触觉设置，省电时暂停自定义振动。Android 8 以下使用系统反馈，部分设备不支持调强度。")
            }
            if(enabled)put(chip("试按振动"){}.apply {
                setOnClickListener { it.keyFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP) }
            })
        }
        val motionPref=KeyMotion.pref(this)
        card("键帽动效 · "+source(own.motions!=null)){
            val ctx=this@ControlCenter
            val simple=p.flag("minimal_keyboard",false)
            val painter=KeyPainter(ctx,simple)
            val selected=p.number(motionPref,0)
            val fx=KeyMotion.create(ctx,p,simple,painter.skin.dark)
            line {
                (listOf("关闭")+resolved.motions.orEmpty().map { it.name }).forEachIndexed { i,title ->
                    button(title,i==selected){ p.set(motionPref,i);show() }
                }
            }
            if(owner!=null && (own.motions!=null || own.taps!=null)){
                val key="theme/$owner/use_default_feedback"
                val useDefault=p.flag(key,false)
                button(if(useDefault)"恢复主题预设" else "改用内置包预设"){
                    p.store.edit().putBoolean(key,!useDefault).remove(motionPref).apply()
                    show()
                }
                note("切换会关闭本主题动效，不改全局振动设置。")
            }
            val samples=LinearLayout(ctx).apply {
                setBackgroundColor(painter.skin.base)
                setPadding(dp(5),dp(5),dp(5),dp(5))
            }
            for(text in listOf("A","S","D","F","G")){
                samples.addView(object:View(ctx){
                    private val key=Key(text.lowercase())
                    private var start=0L
                    init {
                        contentDescription="试按 "+text
                        setOnClickListener { start=fx?.begin(this) ?: 0L }
                    }
                    private fun face(c:Canvas)=painter.drawKey(c,key,text,"","",width,height,isPressed)
                    override fun onDraw(canvas:Canvas){
                        if(fx==null)face(canvas) else fx.draw(this,canvas,start){face(canvas)}
                    }
                },LinearLayout.LayoutParams(0,dp(56),1f))
            }
            put(samples,8)
            note(if(selected!=0 && fx==null)"系统已关闭动画或设备内存较低，保留静态键帽。"
                else "点击上方按键试用。按主题记忆，下次唤起键盘生效。")
        }
        card("主题配色"){
            put(menu)
            item("编辑颜色","日夜切换、调色盘、渐变"){go(22)}
        }
        fun render(options:List<InterfaceTheme>){
            val activePalette=InterfaceState.current(this)
            val chosen=activePalette?.name
            val dark=if(p.flag("minimal_keyboard",false))p.minimalDark else p.night
            menu.line {
                for(i in 0..8){
                    addView(View(this@ControlCenter).apply {
                        background=tile(p.tone(i,dark),5)
                    },LinearLayout.LayoutParams(0,dp(26),1f).apply { if(i>0)marginStart=dp(3) })
                }
            }
            menu.button("配色  ·  "+(chosen ?: "沿用原设置")+"  ›"){
                val box=column().apply { setPadding(dp(18),dp(6),dp(18),dp(14)) }
                val popup=AlertDialog.Builder(this).setTitle("选择配色")
                    .setView(ScrollView(this).apply { addView(box) }).setNegativeButton("取消",null).create()
                box.button("沿用原设置",chosen==null){
                    InterfaceState.palette(this@ControlCenter,null)
                    popup.dismiss()
                    show()
                }
                options.forEach { t ->
                    val colors=if(dark)t.night else t.day
                    box.put(chip((if(t==activePalette)"✓  " else "")+t.name+"    Aa"){
                        InterfaceState.palette(this@ControlCenter,t)
                        popup.dismiss()
                        show()
                    }.apply {
                        background=tile(colors[1],12).apply { setStroke(dp(if(t==activePalette)3 else 1),colors[4]) }
                        setTextColor(colors[2])
                    },8)
                }
                popup.show()
            }
        }
        if(owner==null)render(InterfaceState.builtins)
        else {
            val token=generation
            lifecycleScope.launch {
                val themes=withContext(Dispatchers.IO){
                    installed.find { it.name==owner }?.let { runCatching { ResourcePacks.read(it).themes }.getOrNull() }
                }
                if(token==generation){
                    if(themes==null)menu.note("主题文件缺失或不兼容，请重新导入，或选择系统内置。")
                    else render(themes.ifEmpty { InterfaceState.builtins })
                }
            }
        }
        if(classic)card("经典主题"){ item("背景","罗盘、时钟与四维超立方体"){go(20)} }
        if(ThemeParts.wheel(this))card { item("轮盘","动作、位置与配色"){go(23)} }
        val sources=(listOfNotNull(owner)+listOf("效果","背景","H5键面").mapNotNull { ResourcePacks.selected(this,it) }).distinct()
        val token=generation
        lifecycleScope.launch {
            val packs=withContext(Dispatchers.IO){
                installed.filter { it.name in sources }.mapNotNull { runCatching { ResourcePacks.read(it) }.getOrNull() }
            }
            if(token!=generation)return@launch
            for(pack in packs){
                if(pack.title==owner && pack.media!=null)mediaOptions(pack.title,pack.media,pack.pages)
                if(pack.controls.isNotEmpty())themeOptions(pack)
            }
        }
    }

    private fun previewDeck(media:ThemeMedia,pages:Map<String,KeyPage>,enable:Runnable){
        if(pages.isEmpty()){
            PolarPanel.confirm(this,media,enable)
            return
        }
        val names=pages.keys.toTypedArray()
        AlertDialog.Builder(this).setTitle("选择虚拟预览页").setItems(names){ _,index ->
            val page=pages.getValue(names[index])
            val sample=KeyboardGrid(this,page)
            for(row in page.rows)for(key in row.keys){
                sample.addView(TextView(this).apply {
                    text=when(key.main){
                        "language" -> "中英"
                        "Spacer" -> ""
                        " " -> "空格"
                        else -> key.main.removePrefix("letters:")
                    }
                    setTextColor(0xff153444.toInt())
                    gravity=Gravity.CENTER
                    textSize=12f
                    setSingleLine(true)
                })
            }
            PolarPanel.confirm(this,media,sample,enable)
        }.show()
    }
    private fun mediaOptions(id:String,media:ThemeMedia,pages:Map<String,KeyPage>){
        val ctx=this
        val prefs=PackAccess.store(ctx)
        card("通用媒体"){
            note("仅本机启用。默认仅外观。网页不接收文字、键名或坐标。重新打开键盘生效。")
            for(i in ThemeMedia.SLOTS.indices){
                val bit=1 shl i
                if(media.available and bit==0)continue
                val panel=i==0 && media.panel()
                val title=if(panel)"H5 外观接管 · 关闭即扩展原生" else ThemeMedia.LABELS[i]
                if(media.approved and bit==0 || (i<3 && android.os.Build.VERSION.SDK_INT<26)){
                    note("$title · 仅保留导出，未审核或系统版本不支持")
                    continue
                }
                put(Switch(ctx).apply {
                    text=title
                    isChecked=prefs.getInt("$id/media",0) and bit!=0 && (!panel || (prefs.getBoolean("$id/panel",false) && prefs.getString("$id/panelHash","")==PolarPanel.fingerprint(media.bytes(0))))
                    var confirmed=false
                    setOnCheckedChangeListener { _,on ->
                        if(panel && on && !confirmed){
                            isChecked=false
                            previewDeck(media,pages){
                                confirmed=true
                                isChecked=true
                                confirmed=false
                            }
                            return@setOnCheckedChangeListener
                        }
                        val old=prefs.getInt("$id/media",0)
                        prefs.edit().apply { if(panel)putBoolean("$id/panel",on).putString("$id/panelHash",if(on)PolarPanel.fingerprint(media.bytes(0)) else "") }.putInt("$id/media",if(on)old or bit else old and bit.inv()).apply()
                    }
                })
            }
            if(android.os.Build.VERSION.SDK_INT>=26 && media.panel() && media.approved and 1!=0)put(Switch(ctx).apply {
                val grant="$id/beat/"+PolarPanel.fingerprint(media.bytes(0))
                text="离线节奏反馈 · 不含位置，可能暴露打字节奏"
                isChecked=prefs.getBoolean(grant,false)
                setOnCheckedChangeListener { _,on -> prefs.edit().putBoolean(grant,on).apply() }
            })
            fun percent(key:String,caption:String,initial:Int){
                val value=prefs.getInt("$id/$key",initial)
                val title=label("$caption · $value%",15,muted)
                put(title)
                put(SeekBar(ctx).apply {
                    max=100
                    progress=value
                    contentDescription=caption
                    setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                        override fun onProgressChanged(b:SeekBar,n:Int,user:Boolean){
                            title.text="$caption · $n%"
                            if(user)prefs.edit().putInt("$id/$key",n).apply()
                        }
                        override fun onStartTrackingTouch(b:SeekBar){}
                        override fun onStopTrackingTouch(b:SeekBar){}
                    })
                })
            }
            if(media.available and 15!=0)percent("opacity","媒体不透明度",media.opacity)
            if(media.available and 16!=0)percent("volume","音量",media.volume)
        }
    }

    private fun themeOptions(pack:ResourcePack){
        val ctx=this
        card(pack.title){
            val sample=label("✦",24,accent,true).apply { gravity=Gravity.CENTER }
            fun refresh(){
                val effect=pack.motion(ctx)
                sample.text=when { effect==null->"效果已关闭";effect.fly->"✦";else->"◎" }
                sample.setTextColor(effect?.tint ?: accent)
                sample.animate().cancel()
                sample.translationY=0f
                sample.scaleX=1f
                sample.scaleY=1f
                if(effect!=null){
                    if(effect.fly) sample.translationY=dp(12).toFloat()
                    else { sample.scaleX=.3f;sample.scaleY=.3f }
                    sample.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(effect.duration.toLong()).start()
                }
            }
            if(pack.effect!=null){put(sample);refresh()}
            for(o in pack.controls){
                if(o.condition.isNotEmpty() && pack.controls.first { it.id==o.condition }.value(ctx,pack.title)==0)continue
                val n=o.value(ctx,pack.title)
                fun save(v:Int){o.save(ctx,pack.title,v);show()}
                when(o.type){
                    "switch"->put(Switch(ctx).apply {
                        text=o.label
                        isChecked=n==1
                        setOnCheckedChangeListener { _,on -> save(if(on)1 else 0) }
                    },12)
                    "slider"->{
                        val caption=label(o.label+" · "+n)
                        put(caption,12)
                        put(SeekBar(ctx).apply {
                            max=(o.high-o.low)/o.step
                            progress=(n-o.low)/o.step
                            contentDescription=caption.text
                            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                                override fun onStartTrackingTouch(bar:SeekBar){}
                                override fun onStopTrackingTouch(bar:SeekBar){}
                                override fun onProgressChanged(bar:SeekBar,v:Int,user:Boolean){
                                    if(user){
                                        val value=o.low+v*o.step
                                        caption.text=o.label+" · "+value
                                        bar.contentDescription=caption.text
                                        o.save(ctx,pack.title,value)
                                        refresh()
                                    }
                                }
                            })
                        })
                    }
                    else->item(o.label,o.choices[n]){
                        AlertDialog.Builder(ctx).setTitle(o.label).setSingleChoiceItems(o.choices.toTypedArray(),n){ d,i ->
                            d.dismiss();save(i)
                        }.show()
                    }
                }
                if(o.help.isNotEmpty())note(o.help)
            }
            note("重新打开键盘生效。")
            if(pack.wall?.studio!=null || pack.keyHtml?.studio!=null){
                note("脚本不自动运行。调整参数后，按需重新生成图片。")
                if(android.os.Build.VERSION.SDK_INT>=29)button("生成图片与管理权限"){visualAccess(pack)}
                button("预览已生成的主题"){previewResource(pack)}
            }
            button("恢复本主题参数默认值"){pack.controls.forEach { it.save(ctx,pack.title,it.initial) };show()}
        }
    }

    private fun studioPage(){
        body.line { put(chip(" ‹ 返回 "){back()});put(label("AI 工作室",21,ink,true),12,1f) }
        val source=ResourcePacks.installed(this).find { it.name==InterfaceState.owner(this) }
            val studio=ThemeStudio(applicationContext,source)
            val token=generation
            lifecycleScope.launch {
                var opened=false
                try{
                    val picture=withContext(Dispatchers.IO){studio.open()}
                    if(token==generation && !isFinishing){
                        studioEditor(studio,InterfaceState.title(this@ControlCenter),picture)
                        opened=true
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){toast("主题无法读取，请检查安装文件与大小")}
                finally{if(!opened)withContext(NonCancellable+Dispatchers.IO){studio.close()}}
            }
    }

    private fun studioEditor(studio:ThemeStudio,name:String,initial:StudioFrame){
        var frame=initial
        val profiles=AiProfiles(this)
        val slot=profiles.studio
        val target=profiles.url(slot)
        val model=profiles.model(slot)
        val box=column().apply { setPadding(dp(16),dp(8),dp(16),dp(12)) }
        val preview=StudioPreview(this,this)
        val description=label(preview.bind(frame),13,muted)
        val conversation=column()
        val history=ScrollView(this).apply { addView(conversation) }
        fun message(fromUser:Boolean,text:String){
            conversation.put(label((if(fromUser)"你  ·  " else "工作室  ·  ")+text,14,ink).apply {
                gravity=if(fromUser)Gravity.END else Gravity.START
                setPadding(dp(10),dp(7),dp(10),dp(7))
                background=tile(ColorUtils.blendARGB(surface,ink,if(fromUser).12f else .045f),12)
            },5)
            if(conversation.childCount>24)conversation.removeViewAt(0)
            history.post { history.fullScroll(View.FOCUS_DOWN) }
        }
        message(false,"描述你想要的键盘，修改会显示在上方预览里。")
        val advanced=column().apply { visibility=View.GONE }
        val prompt=EditText(this).apply {
            hint="例如，把键帽改成浅蓝色圆角"
            minLines=2
            maxLines=6
            isSaveEnabled=false
            imeOptions=imeOptions or 0x1000000
        }
        val capture=CheckBox(this).apply { text="本次附带预览图 · 先核对再发送" }
        val full=CheckBox(this).apply { text="包含本地素材、视频帧及已生成的模板图" }
        val review=CheckBox(this).apply { text="本次工作室会话允许模型请求看图 · 每次确认" }
        var offerPreview:(()->Unit)?=null
        val status=label("工作区仅保留到关闭，原主题不变。",13,muted)
        box.put(label(name,17,ink,true))
        box.background=tile(surface,18)
        var running=false
        var closed=false
        fun perform(saving:Boolean=false,task:()->StudioFrame?){
            if(running || closed)return
            running=true
            status.text="正在处理…"
            lifecycleScope.launch {
                try{
                    val result=withContext(Dispatchers.IO){task()}
                    if(result==null && !saving){
                        status.text="模型请求预览。核对图片和服务后可继续，或手动勾选附图再发。"
                        val offer=offerPreview
                        if(offer!=null && review.isChecked)box.post { if(!closed && !running && review.isChecked)offer() }
                    }else if(result==null){
                        back()
                        toast("已另存主题。请在主题列表选择，编辑页可导出 ZIP。")
                    }else{
                        frame=result
                        description.text=preview.bind(frame)
                        capture.isChecked=false
                        message(false,"已更新预览 · "+description.text)
                        status.text="检查差异后可另存为新主题。"
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){status.text="操作未完成。请检查服务配置、额度、图像支持、返回格式或主题限制。"}
                finally{
                    running=false
                    offerPreview=null
                    if(closed || isDestroyed)withContext(NonCancellable+Dispatchers.IO){studio.close()}
                    else{
                    }
                }
            }
        }
        fun inspect(title:String,text:String){
            val content=label(text,13,ink).apply { setPadding(dp(16),dp(8),dp(16),dp(8)) }
            AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(content) })
                .setPositiveButton("返回",null).show()
        }
        box.addView(preview,LinearLayout.LayoutParams(-1,dp(200)))
        box.put(description)
        box.line {
            button("切换页面"){if(!running)description.text=preview.bind(frame,advancePage=true)}
            button("切换配色与日夜"){if(!running)description.text=preview.bind(frame,advanceColor=true)}
        }
        box.addView(history,LinearLayout.LayoutParams(-1,dp(112)))
        box.put(status,6)
        box.put(prompt)
        advanced.note("点按试效果，不输入文字。修改后自动刷新。网页背景使用原生回退，Studio 模板需单次授权。")
        advanced.button("生成离线 Studio 预览"){
            if(running)return@button
            val pack=frame.pack
            if(pack.wall?.studio==null && pack.keyHtml?.studio==null){toast("当前主题没有 Studio 模板");return@button}
            if(android.os.Build.VERSION.SDK_INT<29){toast("需要 Android 10 以上和受支持的脚本沙箱");return@button}
            val access=pack.wall?.access ?: pack.keyHtml?.access ?: return@button
            confirm("在隔离沙箱中运行一次此副本的离线 JavaScript？可能耗电，禁止联网。结果只在当前预览显示。内容指纹 "+access.fingerprint){
                perform { studio.renderOnce(frame) }
            }
        }

        advanced.note(if(target.isEmpty())"尚未配置模型。关闭后在「AI 服务」设置。" else "$model · $target")

        advanced.put(capture)
        advanced.put(full)
        advanced.put(review)
        advanced.note("完整图可能含私人照片或视频画面。只分享有权发送的内容。未勾选素材时仅重绘键面。")
        advanced.button("查看将发送的主题源码"){
            if(!running)inspect("主题源码",studio.files.toString(2))
        }
        advanced.button("手动编辑源码"){
            if(running)return@button
            val files=studio.files
            val names=files.keys().asSequence().toList().toTypedArray()
            AlertDialog.Builder(this).setTitle("选择工作区文件").setItems(names){ _,index ->
                val file=names[index]
                val editor=EditText(this).apply {
                    isSaveEnabled=false
                    typeface=Typeface.MONOSPACE
                    textSize=13f
                    imeOptions=imeOptions or 0x1000000
                    maxLines=16
                    setText(files.getString(file))
                }
                AlertDialog.Builder(this).setTitle(file).setView(editor).setNegativeButton("取消",null)
                    .setPositiveButton("校验并预览"){ _,_ ->
                        val patch=org.json.JSONObject().put(file,editor.text.toString()).toString()
                        perform { studio.patch(patch) }
                    }.show()
            }.show()
        }
        fun reviewRequest(request:String,files:org.json.JSONObject,include:Boolean,reply:Boolean){
            if(running || closed)return
            val snapshot=frame
            val rich=include && full.isChecked
            val image=try { if(include)preview.capture(rich) else null }
            catch(_:Exception){
                status.text="预览尚未就绪或无法读取本地帧，未发送。请稍后重试或取消包含素材。"
                return
            }
            val scope=when {
                !include->"不附图"
                !rich->"仅原生键面，不含二进制素材或模板图"
                else->"工作区本地素材与已渲染模板，动画使用固定示例"+
                    (if(snapshot.pack.wall?.type=="video")" · 含本地 MP4 单帧" else "")+
                    (if(snapshot.pack.wall?.type=="html")" · 网页为原生回退" else "")+
                    (if(snapshot.pack.wall?.studio!=null && snapshot.wall==null ||
                        snapshot.pack.keyHtml?.studio!=null && snapshot.atlas==null)" · Studio 未生成，采用原生回退" else "")
            }
            val body=column().apply {
                setPadding(dp(16),dp(8),dp(16),dp(16))
                put(label("服务 · "+target+"\n模型 · "+model,15,ink,true))
                note("工作区 · "+name+" · "+description.text)
                note(scope)
                if(image!=null)put(ImageView(this@ControlCenter).apply {
                    adjustViewBounds=true
                    setImageBitmap(image)
                },8)
                note("将发送下列要求、当前清单和 HTML/CSS/JS 源码"+(if(include)"及上图" else "")+"。请检查隐私、素材许可与密钥，服务商可能保存数据并收费。")
                put(label(request,14,ink),8)
                button("核对本次源码"){inspect("将发送的源码",files.toString(2))}
            }
            AlertDialog.Builder(this).setTitle(if(reply)"模型请求查看预览" else "核对本次发送")
                .setView(ScrollView(this).apply { addView(body) })
                .setNegativeButton("取消",null)
                .apply {
                    if(include)setNeutralButton(if(rich)"仅键面" else "包含素材"){ _,_ ->
                        full.isChecked=!rich
                        reviewRequest(request,files,true,reply)
                    }
                }
                .setPositiveButton("确认发送"){ _,_ ->
                    if(closed || running || snapshot!==frame || target!=profiles.url(profiles.studio) ||
                        model!=profiles.model(profiles.studio) || files.toString()!=studio.files.toString()){
                        toast("工作区或服务已变化，请重新核对")
                        return@setPositiveButton
                    }
                    if(!reply){ message(true,request);prompt.setText("") }
                    capture.isChecked=false
                    if(include)full.isChecked=false
                    if(!include && review.isChecked){
                        offerPreview={reviewRequest(request,files,true,true)}
                    }
                    perform {
                        val png=image?.let(studio::screenshot)
                        studio.patch(WritingTools(applicationContext).design(target,model,request,files,png,
                            if(png==null)null else scope,reply))
                    }
                }.show()
        }
        box.button("发送消息",true){
            if(running)return@button
            val request=prompt.text.toString().trim()
            if(request.length !in 1..3000 || target.isEmpty()){toast("请配置服务并输入 1–3000 字开发要求");return@button}
            val files=studio.files
            if(files.toString().length>65536){toast("源码超过 65536 字符，请精简主题");return@button}
            reviewRequest(request,files,capture.isChecked,false)
        }
        box.line {
            button("查看差异"){if(!running)inspect("相对原始副本",studio.changes())}
            button("撤销一步"){
                if(!running && studio.undoable)perform { studio.undo() } else toast("没有可撤销的修改")
            }
        }
        box.button("素材、授权与源码  ▾"){
            advanced.visibility=if(advanced.visibility==View.VISIBLE)View.GONE else View.VISIBLE
        }
        box.put(advanced)
        box.button("另存为新主题"){
            if(!running)confirm("确认将当前副本安装为独立主题？不会自动启用或授权。"){
                perform(true) { studio.save();null }
            }
        }
        closeStudio={
            closed=true
            preview.close()
            if(!running)lifecycleScope.launch(NonCancellable+Dispatchers.IO){studio.close()}
        }
        body.put(box,10)
    }

    private fun editInterface(){
        val owner=InterfaceState.owner(this)
        val folder=ResourcePacks.installed(this).find { it.name==owner }
        card("正在编辑 · "+InterfaceState.title(this)){
            val feedback=ResourcePacks.feedback(this@ControlCenter).first
            if(owner!=null)note(if(p.flag("theme/$owner/use_default_feedback",false))"本机使用内置反馈，导出保留作者预设。"
                else "反馈预设 · "+(if(feedback.motions==null)"动效继承" else "动效自定义")+" / "+(if(feedback.taps==null)"振动继承" else "振动自定义"))
            item("AI 工作室","对话修改 · 预览 · 另存副本"){go(26)}
            item("配色、反馈与参数","查看继承项或修改当前主题"){go(25)}
            if(folder!=null){
                val enabled=ThemeParts.wheelConfigured(this@ControlCenter)
                if(p.flag("minimal_keyboard",false))note("轮盘只在完整模式显示，切换极简模式仍保留配置。")
                button(if(enabled)"移除轮盘组件" else "添加轮盘组件"){
                    InterfaceState.store(this@ControlCenter).edit().putBoolean("wheel/"+folder.name,!enabled).apply()
                    show()
                }
            }
            if(ThemeParts.wheel(this@ControlCenter))item("轮盘","外观、候选动作与按键轮盘"){go(23)}
            item("AI 服务","默认密钥与工作室独立配置"){go(18)}

            if(InterfaceState.canUndo(this@ControlCenter))button("撤销上次主题、组件或配色切换"){
                InterfaceState.undo(this@ControlCenter)
                show()
            }
            button("另存主题 ZIP",true){pick("pack_out","Fuxi-Mix.zip")}
            note("保留主题配色、布局、组件、轮盘和作者反馈预设。不会携带个人振动设置、授权或输入数据。")
            button("导出通用主题 · 北极狐"){pick("polar_out","Fuxi-Polar.zip")}
            note("导出通用媒体、日夜配色、基础键帽、主题效果与参数、静态背景（160 KiB 和 1600 像素以内）。通用媒体内的页面原样保留；原生布局、按键选择器、反馈预设与授权留在本机。")
        }
        if(folder!=null)card("主题目录"){
            val dir=ResourcePacks.directory(this@ControlCenter,folder.name)
            put(label(dir.path,13,muted).apply { setTextIsSelectable(true) })
            if(!dir.isDirectory)button("展开到目录"){work("展开主题…"){ResourcePacks.expose(this@ControlCenter,folder)}}
            else {
                line {
                    button("写入配置",true){work("保存主题…"){ResourcePacks.writeSettings(this@ControlCenter,folder)}}
                    button("重新载入"){confirm("使用目录中的文件替换当前主题配置，并重置该主题的网页授权？"){
                        work("校验并载入…"){InterfaceState.select(this@ControlCenter,ResourcePacks.reload(this@ControlCenter,folder))}
                    }}
                }
            }
        }
        keyboardMode(editing=true)
        card("布局与素材"){
            item("添加布局与组件","完整、极简、数字页 · 图案 · H5 · 视频 · 联动与权限"){go(24)}
            if(!p.flag("minimal_keyboard",false))item("布局编辑器","修改当前主题的键位、工具栏与预设"){openEditor()}
            item("候选栏与操作","键盘高度、手势、字体与候选"){go(13)}
            item("剪贴板布局","侧栏位置、按钮顺序与卡片样式"){go(15)}
        }
        card("外观细节"){
            item("键帽与玻璃","文字、边框、透明度"){go(21)}
            if(classic)item("壁纸","图片、视频和四维背景"){go(20)}

        }
    }

    private val skinTab get()=page-20
    private fun appearance() {
        if(page==13 || page==22)card {
            line(0) {
                put(label("候选预览",17,ink,true),0,1f)
                put(chip(" 切换示例 ") { demo=(demo+1)%3; show() })
            }
            val sample=listOf(
                listOf(Segment("我","q","wubi86"),Segment("喜欢","fkcq","wubi86"),Segment("苹果","pingguo","pinyin")),
                listOf(Segment("你好","wqvb","wubi86"),Segment("Python","Python","english"),Segment("代码","daima","pinyin")),
                listOf(Segment("就是","yij","wubi86"),Segment("你好","nihao","pinyin"))
            )[demo]
            val word=sample.last()
            val menu=listOf(listOf("苹果","平果","萍果"),listOf("代码","代号","代表"),listOf("你好","你号","拟好"))[demo]
            put(CompositionView(this@ControlCenter,p,wheelPreview=false).apply {
                render(sample.dropLast(1),word.code,Choices(listOf(word),menu.map { word.copy(text=it) }))
            },12)
        }
        if(page==13) {
            body.line(10) {
                listOf("候选","键盘","手势","分词").forEachIndexed { index,name ->
                    button(name,candidateTab==index) { candidateTab=index; show(0) }
                }
            }
            when(candidateTab) {
                0 -> {
                    card("上屏方式") {
                        toggle("仅空格上屏","space_only_commit",false,true)
                        if(p.flag("space_only_commit",false))
                            note("伏羲混输中，点选候选、Shift、英文和符号先保留在整句里，按空格一起输入。")
                    }
                    card("候选栏布局") {
                        val single=p.flag("candidate_single",false)
                        line {
                            button("单列",single) { p.set("candidate_single",true); show() }
                            button("双列",!single) { p.set("candidate_single",false); show() }
                        }
                        note(if(single) "一行横排候选。点上方的蓝色编码切换选词位置。"
                            else "整句悬浮在候选上方，空闲时只保留一行工具栏。")
                        toggle("显示整句编码","show_code",true,true)
                        if(!single) {
                            toggle("在键盘上方悬浮显示分段编码","floating_code",true,true)
                            toggle("显示候选编码提示","show_tips",true,true)
                        }
                        slider("自定义翻页键步长","menu_rows",3,12,7)
                        slider("上边距（dp）","candidate_top",0,16,p.number("candidate_inset",2))
                        slider("下边距（dp）","candidate_bottom",0,16,p.number("candidate_inset",2))
                        toggle("按输入方案着色","color_text",true,true)
                        slider("词组间距","gap",0,60,4)
                    }
                    card("文字") {
                        listOf("编码","整句","候选").forEachIndexed { i,title ->
                            val key=listOf("code","text","menu")[i]
                            val font=key+"_font"
                            item(title+"字体",FuxiPrefs.fonts[p.number(font,0)]) {
                                AlertDialog.Builder(this@ControlCenter).setTitle(title+"字体")
                                    .setItems(FuxiPrefs.fonts.toTypedArray()) { _,n -> p.set(font,n); show() }.show()
                            }
                            slider(title+"字号",key+"_size",if(i==0) 8 else 10,if(i==1) 60 else 40,listOf(11,18,18)[i])
                        }
                    }
                }
                1 -> {
                    card("布局") {
                        slider("键盘上边距（dp）","keyboard_top",0,40,2)
                        slider("键盘下边距（dp）","keyboard_bottom",0,60,3)
                        slider("圆角","radius",0,40,9)
                        slider("键区高度","height",180,340,236)
                    }
                    card("全半角与标点") {
                        val mode=p.typingMode
                        line {
                            button("半角  Ab 123",!mode.wide) { p.typingMode=TypingMode(); show() }
                            button("全角  Ａｂ１２３",mode.wide) { p.typingMode=TypingMode(true); show() }
                        }
                        line {
                            button("英符  , . ! ?",!mode.chinese) { p.typingMode=mode.copy(chinese=false); show() }
                            button("中符  ，。！？",mode.chinese) { p.typingMode=mode.copy(chinese=true); show() }
                        }
                        note("选择宽度会同步切换标点。也可以单独切换中英符号。数字页的小数点跟随数字宽度。")
                    }
                }
                2 -> {
                    card("按键手势") {
                        note("长按空格说话，松开识别。下滑 123 打开 Unicode 与十六进制键盘。下滑逗号切换中英，下滑句号输入半角点。有候选时点两侧箭头换词。Shift 横滑滚选，长按输入箭头或制表符。退格横滑连续删除。")
                        note("数值越大，滑动越短就能触发。默认 5，空格移动光标的距离不变。")
                        slider("上滑灵敏度","swipe_up",1,9,5)
                        slider("下滑灵敏度","swipe_down",1,9,5)
                        toggle("按键与选词振动","haptics")
                        item("振动手感","系统默认、主题预设、强度与时长"){go(25)}
                    }
                    card("画手势") {
                        toggle("在键盘上画图触发操作","draw_gestures",true,true)
                        if(p.flag("draw_gestures")) {
                            note("没有待选编码时，从全键盘任一字母起笔，画出闭合图形后松手。顺时针、逆时针都可以。")
                            for(shape in DrawGesture.entries) {
                                val actions=DrawGesture.actions
                                val current=p.string(shape.pref,shape.default)
                                item(shape.title,actions[current] ?: "不绑定") {
                                    AlertDialog.Builder(this@ControlCenter).setTitle(shape.title)
                                        .setSingleChoiceItems(actions.values.toTypedArray(),actions.keys.indexOf(current)) { dialog,index ->
                                            p.set(shape.pref,actions.keys.elementAt(index))
                                            dialog.dismiss()
                                            show()
                                        }.show()
                                }
                            }
                            slider("图形最小宽高（dp）","draw_size",42,120,66)
                        }
                    }
                    card("滑行与纠错") {
                        toggle("拖键拼字","drag_spell",false,true)
                        if(p.flag("drag_spell",false)) {
                            note("从字母键拖入下一个键的中心，短暂停留即可换键。每次松手组成一个词，越过的键不计入。开启后字母区优先拼字，暂停画手势和连续滑行。")
                            toggle("按键抬起和回落动效","spell_motion")
                            slider("换键停留时间（毫秒）","spell_dwell",20,160,65)
                        }
                        toggle("连续滑行输入","glide_input",false,true)
                        if(p.flag("glide_input",false)) {
                            slider("启动距离（按键宽高 %）","glide_distance",80,250,135)
                            note("默认滑出约 1.35 个键位。容易误触时可调高，想更快启动可调低。")
                        }
                        note("在全键盘连划至少三个字母键后松手。短滑左侧以小写、右侧以大写进入英语候选，后续轻点继续拼词。")
                        toggle("邻键纠错候选","adjacent_keys",true,true)
                        if(p.flag("adjacent_keys",true)) slider("最多显示几条纠错候选","adjacent_limit",1,8,4)
                        note("按当前布局尝试相邻字母，标有 ≈ 的备选需手动点选。纯血 Rime 使用方案自己的候选。")
                    }
                }
                3 -> {
                    card("分词与滑选") {
                        toggle("滑动编码拆合","code_swipe")
                        note("点编码可向后找长词。上滑在手指所在位置切开，下滑与下一词合并。最后一词下滑与前一词合并。点 ↶ 预览另一种末尾切法，按空格确认。")
                        toggle("下拉滑选 · 横向划过候选后松手选中","glide_pick",false)
                        note("开启后，先从候选向下拖一小段，再左右移动。滑回候选栏上方可取消。")

                    }
                }
            }
        } else if(page in 20..24) {
            if(skinTab!=2){dynamicSkin();return}
            card("日夜切换") {
                toggle("键盘跟随系统深色模式","auto_dark",true,true)
                note(if(!p.flag("auto_dark")) "使用常规配色。设置页面仍跟随系统。"
                    else "正在编辑"+(if(p.night) "夜间" else "日间")+"配色。两套颜色和渐变分别保存，夜间默认使用靛蓝。")
            }
            card("主题配色") {
                addView(KeySample(this@ControlCenter),LinearLayout.LayoutParams(-1,dp(64)).apply { topMargin=dp(10) })
                slider("渐变强度（%）",p.themeKey("gradient"),0,100,65)
                slider("键帽不透明度（%）",p.themeKey("key_opacity"),0,100,89)
                line {
                    button("导入配色",true) { pick("theme_in") }
                    button("导出配色") { pick("theme_out","fuxi-theme.json") }
                }
                note("支持伏羲 JSON，或按下方调色盘顺序排列的九个 #RRGGBB 色值，用空格、逗号或换行分隔。")
                if(p.string(p.themeKey("previous_theme")).isNotBlank()) button("恢复导入前的配色") {
                    val previous=ThemeSpec.decode(p.string(p.themeKey("previous_theme")))
                    InterfaceState.customize(this@ControlCenter,p.night,previous.colors.withIndex().associate { it.index to it.value })
                    p.set(p.themeKey("gradient"),previous.depth)
                    p.store.edit().remove(p.themeKey("previous_theme")).apply()
                    show()
                }

            }
        }
        if(page==22) card("调色盘 · 点色块调整") {
            FuxiPrefs.colors.forEachIndexed { i,title ->
                val hex="#%06X".format(p.color(i) and 0xffffff)
                line(8) {
                    put(label(title),0,1f)
                    put(chip("  $hex  ") {
                        chooseColor(this@ControlCenter,title,p.color(i)) { selected ->
                            InterfaceState.customize(this@ControlCenter,p.night,mapOf(i to selected))
                            show()
                        }
                    }.apply {
                        background=tile(p.color(i))
                        setTextColor(if(androidx.core.graphics.ColorUtils.calculateLuminance(p.color(i))>.35f) Color.BLACK else Color.WHITE)
                    })
                }
            }
        }
    }
    private fun pluginCenter(){
        body.line(0){put(chip(" ‹ 返回 "){back()});put(label("插件管理",22,ink,true),14,1f);put(chip("刷新"){show()})}
        card("本地安装"){
            note("Android ${android.os.Build.VERSION.RELEASE}  ·  ${android.os.Build.SUPPORTED_ABIS.joinToString(" / ")}")
            button("选择 APK 并检查",true){pick("plugin_apk")}
            note("只接受与主程序同签名的伏羲插件。先检查文件、架构和版本，再由系统确认安装。")
        }
        for(plugin in FuxiPlugin.values()){
            val installed=runCatching{packageManager.getPackageInfo(plugin.pkg,0)}.getOrNull()
            val problem=plugin.status(this)
            card(plugin.title){
                note(listOfNotNull(installed?.versionName,problem ?: if(p.flag(plugin.flag,true))"已启用" else "已停用").joinToString("  ·  "))
                if(problem==null){
                    toggle("允许伏羲使用此插件",plugin.flag,true,true)
                    if(p.flag(plugin.flag,true)){
                        if(plugin==FuxiPlugin.WALL){
                            button("导入 MPKG 壁纸"){openWallpaperPlugin()}
                            if(p.string("wall_live").isNotBlank())toggle("实时渲染","run_live",true,true)
                        }else button("语音设置"){go(18)}
                    }
                }
                line(8){
                    put(chip(if(installed==null)"获取插件" else "查看版本"){openExternal(Intent(Intent.ACTION_VIEW,Uri.parse(plugin.link)))},0,1f)
                    if(installed!=null)put(chip("系统管理 / 卸载"){openExternal(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+plugin.pkg)))},8,1f)
                }
            }
        }
    }
    private fun openExternal(intent:Intent){
        try{startActivity(intent)}catch(_:Exception){toast("系统无法打开此操作")}
    }
    private fun openWallpaperPlugin(){
        if(!FuxiPlugin.WALL.active(this,p)){toast("请先在插件管理中启用壁纸插件");return}
        action="mpkg"
        val pkg=FuxiPlugin.WALL.pkg
        try{picker.launch(Intent().setClassName(pkg,"$pkg.ImportActivity").putExtra("aspect",p.number("last_wall_aspect",1600)/1000f))}
        catch(_:Exception){action="";toast("无法启动壁纸插件")}
    }
    private var pendingPlugin:PluginArchive?=null
    private val sourcePermission=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){
        val apk=pendingPlugin
        pendingPlugin=null
        if(apk!=null && android.os.Build.VERSION.SDK_INT>=26 && packageManager.canRequestPackageInstalls())installPlugin(apk)
        else {apk?.file?.delete();toast("未允许安装，仍可用系统文件管理器打开 APK")}
    }
    private fun installPlugin(apk:PluginArchive){
        if(android.os.Build.VERSION.SDK_INT>=26 && !packageManager.canRequestPackageInstalls()){
            pendingPlugin=apk
            try{sourcePermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))}
            catch(_:Exception){pendingPlugin=null;toast("请在系统文件管理器中打开 APK")}
            return
        }
        val uri=androidx.core.content.FileProvider.getUriForFile(this,"$packageName.plugins",apk.file)
        openExternal(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    private fun inspectPlugin(uri:Uri){
        work("正在检查 APK…",false){
            val result=runCatching{PluginArchive.check(this@ControlCenter,uri)}
            withContext(Dispatchers.Main){
                val apk=result.getOrNull()
                val dialog=AlertDialog.Builder(this@ControlCenter)
                    .setTitle(if(apk==null)"插件检查失败" else "安装插件")
                    .setMessage(apk?.summary ?: result.exceptionOrNull()?.message ?: "无法读取安装包")
                if(apk!=null)dialog.setPositiveButton("继续安装"){_,_->installPlugin(apk)}
                    .setNegativeButton("取消"){_,_->apk.file.delete()}.setOnCancelListener{apk.file.delete()}
                else dialog.setPositiveButton("知道了",null)
                dialog.show()
            }
        }
    }

    private fun resourceCards(){
        val controls=column()
        card("添加或替换布局"){
            put(controls)
            item("导入更多布局","返回主题页，导入含布局的主题"){go(0)}
        }
        val token=generation
        loadingSections++
        lifecycleScope.launch {
            val entries=withContext(Dispatchers.IO){
                ResourcePacks.installed(this@ControlCenter).map { dir ->
                    dir to runCatching { ResourcePacks.read(dir).let { it.parts to (it.wall?.access!=null) } }.getOrNull()
                }
            }
            if(generation!=token)return@launch
            fun picker(container:LinearLayout,part:String,title:String){
                val active=ResourcePacks.selected(this@ControlCenter,part)
                val options=entries.filter { it.second?.first?.contains(part)==true }.map { it.first }
                val names=listOf("使用本机设置")+options.map { it.name }
                container.item(title,active ?: if(options.isEmpty())"本机设置 · 暂无包组件" else "本机设置"){
                    AlertDialog.Builder(this@ControlCenter).setTitle(title)
                        .setSingleChoiceItems(names.toTypedArray(),if(active==null)0 else names.indexOf(active)){ d,i ->
                            d.dismiss()
                            val file=options.getOrNull(i-1)
                            if(file==null){
                                ResourcePacks.choose(this@ControlCenter,part,null)
                                show()
                            } else work("正在应用$title…",false){
                                ResourcePacks.choose(this@ControlCenter,part,ResourcePacks.read(file))
                            }
                        }.show()
                }
            }
            picker(controls,"布局","完整模式 · 字母页")
            picker(controls,"极简26","极简模式 · 26 键")
            picker(controls,"极简九宫","极简模式 · 九宫格")
            picker(controls,"数字页","通用数字页")
            card("外观组件"){
                for(part in listOf("键帽","图案","H5键面","背景","效果"))picker(this,part,part)
                note("背景用于完整模式普通输入框。H5 默认关闭，在下方按版本授权。")
            }
            card("已安装的主题"){
                if(entries.isEmpty())note("暂无主题。导入后可在这里预览、授权和删除。")
                for((dir,entry) in entries){
                    item(ResourcePacks.displayName(this@ControlCenter,dir.name),if(entry==null)"文件损坏 · 删除后重试" else "预览、权限与删除"){
                        resourceCard(dir,entry?.first,entry?.second==true)
                    }
                }
            }
            legacySkin()
            loadingSections--
            restorePosition()
        }
    }

    private fun resourceCard(dir:File,parts:List<String>?,web:Boolean){
        fun load(action:(ResourcePack)->Unit){
            val token=generation
            lifecycleScope.launch {
                val pack=withContext(Dispatchers.IO){ runCatching { ResourcePacks.read(dir) }.getOrNull() }
                if(generation!=token)return@launch
                if(pack==null || !dir.isDirectory)toast("资源缺失或损坏，请重新导入")
                else action(pack)
            }
        }
        val box=column().apply { setPadding(dp(16),dp(8),dp(16),dp(16)) }
        val popup=AlertDialog.Builder(this).setTitle(dir.name).setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("关闭",null).create()
        with(box){
            ResourcePacks.report(this@ControlCenter,dir.name)?.let { note(it) }
            if(parts==null)note("资源损坏或版本不兼容，建议删除后重新导入")
            else {
                note(parts.joinToString(" · ").ifEmpty { "配色包" })
                if(web || "H5键面" in parts){
                    if(android.os.Build.VERSION.SDK_INT>=29)button("网页权限与联网"){
                        popup.dismiss()
                        load { pack -> visualAccess(pack) }
                    } else note("H5 需要 Android 10，当前使用原生外观")
                }
                button("预览此包 · 点击试触"){ popup.dismiss();load { pack ->
                    val pages=pack.pages.keys.toList()
                    if(pages.size<=1)previewResource(pack)
                    else AlertDialog.Builder(this@ControlCenter).setItems(pages.toTypedArray()){ _,i ->
                        previewResource(pack,pages[i])
                    }.show()
                } }
            }
            button("删除此版本",red=true){
                popup.dismiss()
                confirm("删除 ${dir.name} 并停用其已选组件？编辑目录将保留，重新导入不会覆盖旧文件。"){
                    work("正在移除主题…"){ ResourcePacks.remove(this@ControlCenter,dir) }
                }
            }
        }
        popup.show()
    }

    private fun visualAccess(pack:ResourcePack){
        val access=pack.wall?.access ?: pack.keyHtml?.access ?: return
        val box=column().apply { setPadding(dp(20),dp(12),dp(20),dp(16)) }
        val dialog=AlertDialog.Builder(this).setTitle(pack.title+" · H5 实验权限")
            .setView(ScrollView(this).apply { addView(box) }).setPositiveButton("关闭",null).create()
        fun allowed(flag:String)=access.allows(this,flag)
        fun refresh(){
            box.removeAllViews()
            box.note("内容指纹 SHA-256 "+access.fingerprint)
            box.note("纯外观仅提供主题、尺寸和显示状态。任何模式均不向网页提供输入文字、实际按键、触摸坐标、候选内容或剪贴板。撤销运行会一并清除交互、联网与网络缓存。")
            fun option(flag:String,title:String,risk:String){
                val on=allowed(flag)
                box.button((if(on)"撤销 · " else "允许 · ")+title,on){
                    fun change(){
                        if(!pack.dir.isDirectory){ dialog.dismiss();return }
                        access.set(this@ControlCenter,flag,!on)
                        refresh()
                    }
                    if(on)change() else confirm(risk){ change() }
                }
            }
            fun studio(source:StudioArt,panel:KeyPage?,background:Boolean){
                val flag=if(background)"studio" else "keys"
                val name=if(background)"离线背景" else "离线键面"
                val enabled=allowed(flag)
                if(enabled)box.button("撤销并删除 · "+name,true){
                    access.set(this@ControlCenter,flag,false)
                    refresh()
                }
                box.button((if(enabled)"按当前参数重新生成 · " else "授权生成 · ")+name){
                    confirm("该版本含第三方 JavaScript，可能耗电或运行失败。仅在设置页隔离执行一次，禁止联网、输入事件和设备接口。整页模板仅接收预设或包内的静态矩形。确认生成$name？"){
                        dialog.dismiss()
                        work("正在隔离生成$name…"){
                            check(pack.dir.isDirectory)
                            val geometry=panel?.let(PanelGeometry::encode)
                            val encoded=source.render(this@ControlCenter,geometry,background,pack.settings(this@ControlCenter))
                            check(pack.dir.isDirectory)
                            access.set(this@ControlCenter,flag,true)
                            val ok=if(background)access.saveBackground(this@ControlCenter,encoded)
                                else access.saveAtlas(this@ControlCenter,encoded,geometry)
                            if(!ok && !enabled)access.set(this@ControlCenter,flag,false)
                            check(ok) { "无法保存离线图片" }
                        }
                    }
                }
            }
            pack.keyHtml?.let { template ->
                val enabled=allowed("keys")
                val panel=template.panel?.let { PanelGeometry.page(pack) }
                if(template.studio!=null){
                    studio(template.studio,panel,false)
                    return@let
                }
                if(android.os.Build.VERSION.SDK_INT<30 && !enabled){
                    box.note("此键面需要 Android 11 的内容捕获保护，当前保留原生键面。")
                    return@let
                }
                if(panel!=null)box.note("整页面板 · ${template.panel}。仅在设置中提供包内或预设键位矩形、静态字母和数字。布局不匹配时保留原生键面。")
                box.button(if(enabled)"撤销 H5 键面" else "授权生成 H5 键面",enabled){
                    if(enabled){
                        access.set(this@ControlCenter,"keys",false)
                        refresh()
                    }else confirm("允许此版本的审核模板在设置页离线运行一次？系统 WebView 存在安全风险。只生成本地键面图片，不提供用户输入或触摸事件。启用 H5 键面组件后重新打开键盘生效。"){
                        dialog.dismiss()
                        if(pack.dir.isDirectory)generateKeyAtlas(template,panel)
                    }
                }
            }
            pack.wall?.studio?.let { studio(it,null,true) }
            if(pack.wall?.document==null)return
            if(android.os.Build.VERSION.SDK_INT<30){
                box.note("此网页背景需要 Android 11 的内容捕获保护，当前使用原生背景。")
                if(allowed("run"))option("run","本地运行及关联授权","")
                return
            }
            option("run","本地运行","允许该版本的审核页面使用系统 WebView？默认仅显示外观、禁止联网。可能增加耗电，系统 WebView 仍有安全风险。")
            if(allowed("run")){
                option("interaction","交互反馈","网页将感知按下、松开、候选栏显示与消失，开启会撤销此背景的联网权限并删除网络缓存。交互时序可能暴露打字节奏。仍不发送具体按键或文字。确认允许？")
                access.domain?.let { host ->
                    val remote=access.remote
                    box.note("唯一地址 https://"+host+access.resourcePath+" · "+remote.mime+" · 上限 "+remote.limit+" 字节")
                    option("network","手动获取"+remote.title,"允许手动获取 https://$host${access.resourcePath} 并缓存${remote.title}？开启会关闭此背景的交互反馈。路径可能包含跟踪标识。撤销后删除。对方可看到 IP、请求时间和设备网络特征，可能关联身份。不会发送输入内容或交互事件。")
                    if(allowed("network"))box.button("立即获取"+remote.title){
                        val grant=access.networkGrant(this@ControlCenter)
                        if(grant==null){
                            toast("联网授权已变化，请重新确认")
                            refresh()
                            return@button
                        }
                        dialog.dismiss()
                        work("正在获取"+remote.title+"…"){
                            val data=PackPalette.fetch(this@ControlCenter,access,grant)
                            withContext(Dispatchers.Main){ access.saveAsset(this@ControlCenter,grant,data) }
                        }
                    }
                }
            }
        }
        refresh()
        dialog.show()
    }

    @android.annotation.TargetApi(29)
    private fun generateKeyAtlas(template:KeyHtml,panel:KeyPage?){
        val holder=FrameLayout(this)
        val hint=label("正在生成离线键面…",15,ink)
        holder.addView(hint,FrameLayout.LayoutParams(-1,dp(96)))
        val popup=AlertDialog.Builder(this).setView(holder).setCancelable(false).show()
        template.access.set(this,"keys",true)
        val renderer=OfflineWall(holder,hint,template.access,panel){ ok ->
            if(!ok)template.access.set(this,"keys",false)
            popup.dismiss()
            if(!isDestroyed)toast(if(ok)"键面已生成，请选择 H5 键面组件" else "生成失败，保留原生键面")
        }
        popup.setOnDismissListener { renderer.close() }
        renderer.open(requireNotNull(template.document))
    }

    private fun previewResource(pack:ResourcePack,part:String=pack.pages.keys.firstOrNull().orEmpty()){
        val scene=LiquidScene(this)
        val target=when(part){
            "极简26"->"minimal26"
            "极简九宫"->"minimal9"
            "数字页"->"numbers"
            "布局"->"full"
            else->pack.keyHtml?.panel ?: "full"
        }
        val page=pack.pages[part] ?: if(pack.keyHtml?.panel!=null)PanelGeometry.page(pack) else CustomLayout.default.letters
        val painter=KeyPainter(this,target.startsWith("minimal"),pack.caps,pack.pattern,pack.keyHtml)
        val backdrop=painter.panel(page,target)
        val sample=object:View(this@ControlCenter){
            private var slots=emptyList<Slot>()
            private var touched:Position?=null
            override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
                slots=page.slots(w,h)
            }
            override fun onDraw(canvas:Canvas){
                for(slot in slots){
                    val key=page.rows[slot.pos.row].keys[slot.pos.column]
                    canvas.save()
                    canvas.translate(slot.left.toFloat(),slot.top.toFloat())
                    painter.drawKey(canvas,key,key.caption.ifEmpty { Bindings.face(key.main,emptyMap()) },
                        key.up,key.down,slot.right-slot.left,slot.bottom-slot.top,slot.pos==touched)
                    canvas.restore()
                }
            }
            override fun onTouchEvent(e:android.view.MotionEvent):Boolean {
                scene.touch(e)
                touched=if(e.actionMasked==android.view.MotionEvent.ACTION_DOWN ||
                    e.actionMasked==android.view.MotionEvent.ACTION_MOVE) slots.firstOrNull {
                        e.x>=it.left && e.x<it.right && e.y>=it.top && e.y<it.bottom
                    }?.pos else null
                invalidate()
                if(e.actionMasked==android.view.MotionEvent.ACTION_UP)performClick()
                return true
            }
        }
        if(backdrop!=null)sample.background=android.graphics.drawable.BitmapDrawable(resources,backdrop).apply { gravity=Gravity.FILL }
        val frame=FrameLayout(this)
        frame.addView(scene,FrameLayout.LayoutParams(-1,dp(230)))
        frame.addView(sample,FrameLayout.LayoutParams(-1,dp(230)))
        if(pack.wall!=null)scene.begin(p,CustomLayout.default,lifecycleScope,pack.wall)
        else scene.setBackgroundColor(painter.skin.base)
        AlertDialog.Builder(this).setTitle(pack.title).setView(frame).setPositiveButton("关闭",null)
            .setOnDismissListener { scene.end() }.show()
    }

    private fun dynamicSkin(){
        if(skinTab==1)card("分区玻璃"){
            toggle("键帽","liquid",false,true)

            toggle("候选栏","glass_menu",false,true)
            toggle("整句浮窗","glass_sentence",false,true)
            toggle("编码浮窗","glass_code",false,true)
            slider("玻璃不透明度（%）","glass",15,85,36)
        }
        if(skinTab==1)card("键帽与文字"){
            toggle("仅显示按键文字和图标","key_bare",false,true)
            if(!p.flag("key_bare",false))toggle("显示键帽边框与阴影","key_border",true,true)
            toggle("文字加粗","key_bold",false,true)
            if(android.os.Build.VERSION.SDK_INT>=29){
                toggle("实时反色 · 高对比","inverse_keys",false,true)
                note("文字随笔画下方的颜色变化。关闭键帽底色后，文字直接跟随壁纸。")
            }
        }
        if(skinTab==0)card("键盘壁纸"){
            val scene=SkinPack.mode(p)
            val preview=FrameLayout(this@ControlCenter).apply {
                background=tile(p.color(0),16)
                clipToOutline=true
                val wall=LiquidScene(context)
                addView(wall,FrameLayout.LayoutParams(-1,-1))
                addView(KeySample(context).apply { background=null },FrameLayout.LayoutParams(-1,dp(64),Gravity.CENTER))
                setOnTouchListener { _,e -> wall.touch(e);true }
                wall.begin(p,CustomLayout.read(p.string("key_layout")),lifecycleScope)
            }
            addView(preview,LinearLayout.LayoutParams(-1,dp(122)).apply { topMargin=dp(12) })
            for(group in SkinPack.scenes.entries.chunked(3))line {
                for((i,title) in group)button(title,scene==i){
                    if(i==2){
                        val options=SolidMesh.choices
                        val selected=options.keys.indexOf(p.string("solid_id","cube4"))
                        AlertDialog.Builder(this@ControlCenter).setTitle("几何背景 · 选择形状")
                            .setSingleChoiceItems(options.values.toTypedArray(),selected){ dialog,index->
                                p.store.edit().putString("solid_id",options.keys.elementAt(index)).putInt("scene",2).apply()
                                dialog.dismiss();show()
                            }.show()
                    }else{
                        p.set("scene",i);show()
                    }
                }
            }
            if(scene==1){
                slider("模拟水深（厘米）","water_depth",2,30,12)
                slider("触水力度（%）","water_force",25,180,100)
                slider("余波时长（秒）","water_seconds",1,5,3)
                note("浅水波纹较慢，深水传播更快。轻点或滑动上方预览试试。")
            }
            if(scene==5)note("以磁北为基准。设备缺少方向传感器时显示静态表盘。")
            if(scene==6)note("使用系统本地时间，秒针连续走动。")
            if(scene==2)note((SolidMesh.choices[p.string("solid_id","cube4")] ?: "四维超立方体")+"    ·    点超立方体切换形状。正六面体保留原效果，其余展示四维旋转投影。")
            if(scene in 1..2 || scene==6)slider("动画帧率上限","scene_rate",12,48,30)
            line {
                button("导入壁纸"){pick("wall_in")}
                button("项目文件夹"){
                    action="wall_folder"
                    picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
                }
                if(SkinPack.asset(this@ControlCenter,p,"wall_file")!=null)
                    button("使用壁纸",scene==4){p.set("scene",4);show()}
            }
            val installed=FuxiPlugin.WALL.active(this@ControlCenter,p)
            if(installed)button("导入 MPKG · 独立插件"){openWallpaperPlugin()}
            if(scene==4){
                if(installed && p.string("wall_live").isNotEmpty())toggle("运行 MPKG 实时场景","run_live",true,true)
                toggle("完整显示壁纸，保留留白","wall_fit",false,true)
                slider("壁纸遮罩（%）","wall_shade",0,80,26)
            }
            val current=CustomLayout.read(p.string("key_layout")).wallpaper
            if(current.startsWith("pano:"))toggle("陀螺仪控制全景","pano_gyro",false,true)
            if(scene==0&&current.isNotBlank()&&current!="legacy"){
                val label=when(current.substringBefore(':')){"pano"->"全景图";"scene"->"分层场景";else->"布局图片"}
                button("移除$label"){
                    p.set("key_layout",CustomLayout.read(p.string("key_layout")).copy(wallpaper="").encode());show()
                }
            }
            note("可直接导入图片、GIF、动态 WebP、静音循环视频、Wallpaper Engine ZIP 或 scene.pkg。解压后请选择单个项目目录。限 128 MiB，场景取最多 8 层做触摸视差，不执行脚本。")
        }
        if(skinTab==3 && ThemeParts.wheel(this))card("轮盘操作"){
            toggle("玻璃效果","glass_wheel",p.flag("liquid",false),true)
            toggle("长按候选显示轮盘","candidate_wheel")
            item("候选轮盘选项",p.wordWheel.joinToString(" · ") { it.title }) { editCandidateWheel() }
            toggle("滑动或长按打开按键轮盘","symbol_wheel")
            note("上下滑选快捷功能，字母左滑小写、右滑大写，继续拖动可改选。长按 A、O、E、I、U，拖到「声调」后向外滑入半圆选声调。")
            fun adjust(title:String,key:String,range:IntRange,initial:Int) =
                slider(title,key,range.first,range.last,initial)
            slider("轮盘动作距离（%）","wheel_travel",20,100,100)
            note("设为 30% 时，手指滑过三成距离即可选中对应项。贴近边缘时会自动展开扇形。")
            adjust("轮盘大小（%）","wheel_scale",WheelSettings.scale,100)
            adjust("水平偏移（dp）","wheel_dx",WheelSettings.horizontal,0)
            adjust("垂直偏移（dp）","wheel_dy",WheelSettings.vertical,0)
            note("负值向左或向上，正值向右或向下。")
            button("恢复轮盘默认设置") {
                p.clearTheme("wheel_travel","wheel_scale","wheel_dx","wheel_dy")
                show()
            }
            note("沿圆环拖到目标后松开，移回中心取消。忘记会清除本地学习和优先级，内置词仍可出现。")
        }
        if(skinTab==3 && ThemeParts.wheel(this))card("轮盘皮肤"){
            val skin=KeyboardSkin(p)
            for((key,title,default) in listOf(Triple("wheel_bg","扇面",skin.surface),Triple("wheel_fg","文字",skin.ink),Triple("wheel_highlight","选中",skin.primary))){
                val color=p.number(key,default)
                line {
                    put(label(title),0,1f)
                    put(chip("#%06X".format(color and 0xffffff)){
                        chooseColor(this@ControlCenter,title,color){p.set(key,it);show()}
                    }.apply {background=tile(color);setTextColor(if(ColorUtils.calculateLuminance(color)>.18) Color.BLACK else Color.WHITE)})
                }
            }
            slider("不透明度（%）","wheel_alpha",40,100,96)
            slider("扇区间隙","wheel_gap",0,8,1)
            slider("描边粗细","wheel_line",0,4,1)
            line {

                button("恢复配色"){p.clearTheme("wheel_bg","wheel_fg","wheel_highlight");show()}
            }
        }
        if(skinTab==4)resourceCards()
    }
    private fun legacySkin(){
        card("旧版皮肤迁移"){
            note("包含日夜配色、当前布局与自定义按键、图标、轮盘设置和已导入的壁纸。分享前请确认资源许可和按键内容。")
            line {
                button("导入旧皮肤"){pick("skin_in")}
                button("导出旧皮肤",true){pick("skin_out","Fuxi-Skin.zip")}
            }
        }
    }
    private fun useNative(m:Mode) {
        work("正在准备 ${m.label} · 首次编译词典需要一些时间",false) {
            val (dir,id)=files.native(m)
            if(!File(dir,"user/build/$id.schema.yaml").isFile) NativeRime.deploy(dir,id)
            FuxiEngine.release()
            p.store.edit().putString("pure_id",m.key).putBoolean("pure_rime",true)
                .putBoolean("latin_direct",false).apply()
        }
    }

    private fun rimeEditor(m:Mode) {
        work("正在读取 Rime 方案 · 首次使用需编译词典",false) {
            val (root,id)=files.native(m)
            val values=rimeValues(root,id)
            val optionsKey="rime_options/"+m.key
            val switches=schemaSwitches(values)
            val flags=p.string(optionsKey).split(' ').filter { it.isNotEmpty() }.toMutableSet()
            val table=File(root,"user/build/$id.schema.yaml").useLines { lines ->
                lines.any { it.contains("table_translator") }
            }
            withContext(Dispatchers.Main) {
                val edits=IntArray(6) { -1 }
                val content=column().apply {
                    setPadding(dp(22),dp(8),dp(22),dp(16))
                    note(if(m.root==null) "修改内置方案的原生 Rime 配置，仅在纯血模式生效。"
                        else "只修改本方案的 Rime 补丁。拼写器选项在纯血模式生效。")
                    note("仅保存改动项。保存时会先验证部署，失败时保留原方案。")
                    if(switches.isNotEmpty()) {
                        note("方案开关 · 每次开始输入时生效，选择跟随方案可恢复默认")
                        for(option in switches) {
                            val choices=listOf("跟随方案")+option.labels
                            fun title()=option.labels.joinToString(" / ")+"    ·    "+choices[option.choice(flags)+1]
                            val control=chip(title()) {}
                            control.setOnClickListener {
                                AlertDialog.Builder(this@ControlCenter).setTitle(option.names.joinToString(" / "))
                                    .setSingleChoiceItems(choices.toTypedArray(),option.choice(flags)+1) { dialog,i ->
                                        option.select(flags,i-1)
                                        control.text=title()
                                        dialog.dismiss()
                                    }.show()
                            }
                            put(control,6)
                        }
                    }
                    val titles=listOf("未打完时补全候选","启用 Rime 用户词典","表码自动组句","唯一候选自动上屏")
                    for(i in titles.indices) {
                        if(i==2 && !table) continue
                        val initial=values[i].toBooleanStrictOrNull() ?: (i<2)
                        put(Switch(this@ControlCenter).apply {
                            text=titles[i]
                            textSize=15f
                            setTextColor(ink)
                            minHeight=dp(50)
                            isChecked=initial
                            setOnCheckedChangeListener { _,on -> edits[i]=when {
                                on==initial -> -1
                                on -> 1
                                else -> 0
                            } }
                        })
                    }
                    for(i in 4..5) {
                        val title=if(i==4) "最大码长" else "Rime 每页候选数"
                        val min=if(i==4) 0 else 1
                        val limit=if(i==4) 64 else 10
                        val initial=(values[i].toIntOrNull() ?: if(i==4) 0 else 5).coerceIn(min,limit)
                        val name=label("",15,ink,true)
                        fun display(n:Int) { name.text=title+"    "+if(n==0) "不限" else n.toString() }
                        display(initial)
                        put(name,8)
                        put(SeekBar(this@ControlCenter).apply {
                            max=limit-min
                            progress=initial-min
                            minimumHeight=dp(48)
                            contentDescription=name.text
                            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                                override fun onStartTrackingTouch(bar:SeekBar) {}
                                override fun onStopTrackingTouch(bar:SeekBar) {}
                                override fun onProgressChanged(bar:SeekBar,n:Int,fromUser:Boolean) {
                                    display(n+min)
                                    bar.contentDescription=name.text
                                    if(fromUser) edits[i]=if(n+min==initial) -1 else n+min
                                }
                            })
                        })
                    }
                    note("每页候选数控制 Rime 内部翻页，伏羲候选栏仍可连续横滑。自定义翻译器可能忽略部分选项。")
                }
                AlertDialog.Builder(this@ControlCenter).setTitle(m.label+" · Rime")
                    .setView(ScrollView(this@ControlCenter).apply { addView(content) })
                    .setNegativeButton("取消",null)
                    .setPositiveButton("保存并部署") { _,_ ->
                        val selected=flags.joinToString(" ")
                        if(edits.any { it>=0 }) work("正在验证并部署方案…") {
                            SchemeUpdate.change(root,id,null,edits)
                            p.set(optionsKey,selected)
                        } else p.set(optionsKey,selected)
                    }.show()
            }
        }
    }

    private fun manage(m:Mode,modes:List<Mode>) {
        val options=buildList {
            add("可视化 Rime 设置")
            if(m.scheme==Scheme.English) add("英文候选大小写")
            add("修改名称和空格简称")
            if(m.root!=null) add("编辑 Rime 配置")
            add("导出")
            add("删除方案")
        }
        AlertDialog.Builder(this).setTitle(m.label).setItems(options.toTypedArray()) { _,i ->
            when(options[i]) {
                "可视化 Rime 设置" -> rimeEditor(m)
                "英文候选大小写" -> go(7)
                "修改名称和空格简称" -> renameMode(m)
                "编辑 Rime 配置" -> editYaml(m)
                "导出" -> pick("scheme/"+m.key,m.id+if(m.root==null) ".tsv" else ".zip")
                else -> removeModes(listOf(m),modes)
            }
        }.setNegativeButton("取消",null).show()
    }
    private fun renameMode(m:Mode) {
        val name=EditText(this).apply { setSingleLine(); setText(m.label) }
        val short=EditText(this).apply { setSingleLine(); setText(m.short) }
        val dialog=AlertDialog.Builder(this).setTitle("修改方案").setView(column().apply {
            setPadding(dp(22),dp(12),dp(22),0)
            note("方案名称 · 仅在本机显示")
            put(name)
            note("混输时的空格简称 · 最多两个字")
            put(short)
        }).setNegativeButton("取消",null).setNeutralButton("恢复原名") { _,_ ->
            p.store.edit().remove("label/"+m.key).remove("short/"+m.key).apply()
            show()
        }.setPositiveButton("保存",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title=name.text.toString().trim()
            val brief=short.text.toString().trim()
            when {
                title.length !in 1..36 -> name.error="请输入 1 到 36 个字符"
                brief.codePointCount(0,brief.length) !in 1..2 || '&' in brief -> short.error="请输入一到两个字，不含 &"
                else -> {
                    p.store.edit().putString("label/"+m.key,title).putString("short/"+m.key,brief).apply()
                    dialog.dismiss()
                    show()
                }
            }
        }
    }
    private fun editYaml(m:Mode) {
        val file=File(m.root,"source/"+m.id+".schema.yaml")
        if(!file.isFile || file.length()>2_000_000) return toast("无法打开配置文件")
        val editor=EditText(this).apply {
            typeface=Typeface.MONOSPACE
            textSize=14f
            gravity=Gravity.TOP
            minLines=6
            maxLines=17
            setHorizontallyScrolling(true)
            setText(file.readText())
        }
        val dialog=AlertDialog.Builder(this).setTitle(m.id+".schema.yaml").setView(column().apply {
            setPadding(dp(16),0,dp(16),0)
            note("请保留 schema_id。保存时会重新部署，失败时保留原方案。")
            put(editor)
        }).setNegativeButton("取消",null).setPositiveButton("保存并部署",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val document=editor.text.toString()
            work("正在验证配置…") {
                SchemeUpdate.change(requireNotNull(m.root),m.id,document)
                withContext(Dispatchers.Main) { dialog.dismiss() }
            }
        }
    }
    private fun removeModes(group:List<Mode>,modes:List<Mode>) {
        val first=group.first()
        val remain=modes-group.toSet()
        if(remain.isEmpty()) return toast("请先添加或恢复一个方案，至少保留一个可用方案")
        val entire=first.root!=null && remain.none { it.root==first.root }
        val detail=when {
            first.root==null -> "从列表移除，之后可以在输入方案页恢复。"
            entire -> "同时移除这个包的词表和已学词条。"
            else -> "保留同包其他方案和共享词表，移除此方案的已学词条。"
        }
        confirm("删除「"+group.joinToString("、") { it.label }+"」？\n"+detail) {
            work("正在移除…") {
                val next=p.chosen(modes)-group.toSet()
                when {
                    first.root==null -> p.set("hidden/"+first.key,true)
                    entire -> files.remove(first)
                    else -> SchemeUpdate.change(first.root,first.id,null)
                }
                p.save(next.ifEmpty { p.fallback(remain) })
                if(first.root!=null) for(m in group) {
                    p.store.edit().remove("label/"+m.key).remove("short/"+m.key).apply()
                    db.writableDatabase.delete("words","mode=? OR instr(mode || '|',?)>0",arrayOf(m.key,"|"+m.key+"|"))
                }
            }
        }
    }

    private fun choose(modes:List<Mode>,exports:Boolean) {
        val selected=p.chosen(modes)
        card("输入方案  ·  已选 ${selected.size} 项") {
            note(if(p.pure) "纯血 Rime · 单选方案，长按修改 Rime 设置。" else "勾选一项单用，多项混输。长按可修改 Rime 设置、导出或删除。")
            modes.forEach { m ->
                line(3) {
                    val checked=m in selected
                    val title=when(m.scheme) {
                        null -> m.label+"  ·  "+m.id
                        else -> m.label
                    }
                    val box=CheckBox(this@ControlCenter).apply {
                        text=title
                        textSize=16f
                        minHeight=dp(46)
                        setTextColor(if(checked) accent else ink)
                        setOnLongClickListener { manage(m,modes); true }
                        isChecked=checked
                        setOnClickListener {
                            if(p.pure) {
                                isChecked=checked
                                if(!checked) useNative(m)
                                return@setOnClickListener
                            }
                            val next=if(checked) selected-m else selected+m
                            if(next.isEmpty()) {
                                isChecked=true
                                toast("请至少勾选一个方案")
                            } else {
                                p.save(next)
                                show()
                            }
                        }
                    }
                    put(box,0,1f)
                    if(exports && m.scheme==Scheme.English) put(chip(" 大小写 ") { go(7) },6)
                    if(exports && m.scheme!=null) put(chip(" 导出 ") { pick("scheme/"+m.key,m.key+".tsv") },6)
                }
            }
            note("空格显示  ·  "+selected.caption())
            val hidden=Scheme.entries.filter { it!=Scheme.Mixed && p.flag("hidden/"+it.name,false) }
            if(hidden.isNotEmpty()) button("恢复内置方案") {
                AlertDialog.Builder(this@ControlCenter).setTitle("选择要恢复的方案")
                    .setItems(hidden.map { it.label }.toTypedArray()) { _,index ->
                        p.set("hidden/"+hidden[index].name,false)
                        show()
                    }.show()
            }
            if(selected.any { it.scheme==Scheme.Natural }) note("自然码双拼    nihk 你好    vsgo 中国    uijx 世界")
        }
    }

    private fun schemes() {
        val modes=files.modes()
        card("辅助输入") {
            item("模型推理","N-gram · Transformer") { go(6) }
            toggle("开启反查","reverse_code",false,true)
            if(p.flag("reverse_code",false)) {
                toggle("仅大写输入时反查","reverse_upper",false,true)
                if(p.flag("reverse_upper",false)) note("在中文方案下点 Shift 后输入，或右滑字母，即可用大写编码反查。连续输入到上屏为止，不转为英文，只显示查到的编码。英文直输不受影响。")
                val names=listOf("自动互查","五笔 86","白霜全拼","自然码双拼")
                val index=p.number("reverse_target",0).coerceIn(0,3)
                item("反查方案",names[index]) {
                    AlertDialog.Builder(this@ControlCenter).setItems(names.toTypedArray()) { _,n ->
                        p.set("reverse_target",n);show()
                    }.show()
                }
                note("高亮候选显示另一方案的编码，优先完整词码。自动模式下五笔查全拼，拼音和双拼查五笔。")
            }
        }
        card("输入引擎") {
            put(Switch(this@ControlCenter).apply {
                text="纯血 Rime 模式"
                textSize=16f
                setTextColor(ink)
                minHeight=dp(48)
                isChecked=p.pure
                setOnClickListener {
                    isChecked=p.pure
                    if(p.pure) {
                        p.set("pure_rime",false)
                        show()
                    } else {
                        val selected=p.chosen(modes)
                        if(selected.size==1) useNative(selected.single())
                        else AlertDialog.Builder(this@ControlCenter).setTitle("选择一个 Rime 方案")
                            .setItems(modes.map { it.label }.toTypedArray()) { _,n -> useNative(modes[n]) }
                            .setNegativeButton("取消",null).show()
                    }
                }
            })
            note("保留伏羲键盘。编码、分页、选词和学习由单个原生 Rime 方案处理。暂停混输、本地模型、云端候选和伏羲词频排序。关闭后恢复之前的勾选。")
            if(p.pure) {
                p.chosen(modes).singleOrNull()?.takeIf { it.root!=null }?.let { mode ->
                    val active=files.luaEnabled(mode)
                    button(if(active)"取消此方案的 Lua 授权" else "信任此方案并启用 Lua"){
                        fun updateLua()=work("正在更新 Lua 权限…"){
                            files.allowLua(mode,!active)
                            FuxiEngine.release()
                        }
                        if(active)updateLua() else confirm("仅信任你检查过的方案。Lua 脚本可读取输入和应用数据，修改脚本后需重新授权。"){updateLua()}
                    }
                    note("仅在纯血模式的普通输入框运行。脚本变更后请取消再重新授权。")
                }
                toggle("普通标点交给 Rime 方案","native_punct",false)
                toggle("软键盘可见时接管外接键盘输入","native_hardware",false)
                note("默认用伏羲中英符号设置。启用后先让方案处理，轮盘固定符号仍直接输入。九宫格需点选具体字母。隐私输入不写入 Rime 用户词典。")
            }
        }
        choose(modes,true)
        card("自定义方案") {
            note("选择一个可信的 Rime ZIP。先勾选要导入的方案，自动从包内和本机补齐依赖。缺少文件时可继续选择补充 ZIP。支持原生表码、拼音、rime.lua 与 lua 目录。脚本默认关闭。")
            button("导入 ZIP",true) { pick("import") }
        }
        modes.filter { it.root!=null }.groupBy { it.root }.values.forEach { group ->
            val m=group.first()
            card(group.joinToString(" · ") { it.label }) {
                note(group.joinToString("  /  ") { it.id })
                line {
                    button("导出 ZIP",true) { pick("scheme/"+m.key,m.id+".zip") }
                    button("移除整包",red=true) { removeModes(group,modes) }
                }
            }
        }
    }

    private fun clipboardSettings() {
        body.line(0) {
            put(chip(" ‹ 返回 ") { back() })
            put(label("剪贴板与常用语",21,ink,true),12,1f)
        }
        card("剪贴板布局") {
            line {
                button("左侧栏",!p.flag("clip_right",false)) { p.set("clip_right",false);show() }
                button("右侧栏",p.flag("clip_right",false)) { p.set("clip_right",true);show() }
            }
            slider("侧栏宽度（dp）","clip_width",42,82,54)
            toggle("显示设备、时间和分类","clip_metadata")
            toggle("编辑侧栏按钮","clip_configure",false,true)
            if(p.flag("clip_configure",false)) {
                val order=ClipRail.order(p).toMutableList()
                val hidden=ClipRail.hidden(p).toMutableSet()
                order.forEachIndexed { i,name ->
                    line(3) {
                        put(label(name,14,if(name in hidden) muted else ink),0,1f)
                        put(chip(if(name in hidden) "显示" else "隐藏") {
                            if(!hidden.add(name)) hidden.remove(name)
                            p.set("clip_hidden",hidden.joinToString("|"));show()
                        })
                        for(step in listOf(-1,1)) put(chip(if(step<0) "↑" else "↓") {
                            if(i+step in order.indices) {
                                Collections.swap(order,i,i+step)
                                p.set("clip_order",order.joinToString("|"));show()
                            }
                        }.apply { isEnabled=i+step in order.indices },4)
                    }
                }
                button("恢复默认侧栏") {
                    p.store.edit().remove("clip_order").remove("clip_hidden").remove("clip_width").remove("clip_right").apply()
                    show()
                }
            }
        }
        card("剪贴板历史") {
            toggle("工具栏提示新复制内容与验证码","clip_suggest")
            note("普通输入框和数字框显示两分钟，点验证码只粘贴数字，点正文粘贴全文。密码框和隐私模式隐藏。")
            toggle("剪贴板向上展开","clip_up",false)
            note("左栏可滚动。检索时临时展开到键盘上方，可查文本和设备名。点收回恢复原高度。")
            toggle("系统剪贴板同步到伏羲","auto_clips",true,true)
            note("开启后，伏羲作为默认输入法运行时会收录系统复制的文本，单条上限 64 KiB。系统标记为敏感的文本不会自动收录。")
            toggle("剪贴板隐私保护","clip_protect",true,true)
            note(if(p.flag("clip_protect")) "隐私输入时暂停记录并隐藏历史，仍可手动粘贴。"
                else "已关闭保护。即使处于隐私模式或密码框，也可查看历史，自动记录按上方开关运行。")
            note("伏羲复制和剪切只保存在内部。长按条目，再点「复制到系统」可写入系统剪贴板。")
            if(!p.flag("auto_clips",true)) toggle("仅打开剪贴板时保存","remember_clips",false)
            toggle("粘贴历史或常用语后返回键盘","clip_return",false)
            toggle("紧凑卡片 · 每条显示一行","clip_compact",false)
            slider("剪贴板字号","clip_size",12,22,15)
            item("历史上限","${p.clipLimit} 条 · 点此调整（1 至 9999）") {
                val field=EditText(this@ControlCenter).apply {
                    inputType=android.text.InputType.TYPE_CLASS_NUMBER
                    setText(p.clipLimit.toString())
                    selectAll()
                }
                AlertDialog.Builder(this@ControlCenter).setTitle("历史条数（1 至 9999）").setView(field)
                    .setNegativeButton("取消",null).setPositiveButton("保存") { _,_ ->
                        val n=field.text.toString().toIntOrNull()
                        if(n==null || n !in 1..9999) toast("请输入 1 至 9999 的整数")
                        else {
                            fun applyLimit() {
                                p.set("clip_limit",n)
                                p.history.limit(n)
                                show()
                            }
                            if(n<p.clipLimit) confirm("只保留前 $n 条记录，超出的记录将删除，置顶优先保留。常用语不受影响。") { applyLimit() }
                            else applyLimit()
                        }
                    }.show()
            }
            button("清空本机历史",red=true) { confirm("清空伏羲剪贴历史？系统剪贴板和常用语将保留。") {
                p.history.clear()
                show()
            } }
        }
        card("常用语") {
            button("＋ 新建常用语",true) { editPhrase(null) }
            note("长按工具栏剪贴板直达常用语。长按任一条文本后，依次点选多条，点「换行」切换空格或连写，再点「拼接粘贴」。")
            for(value in p.phrases) line {
                put(label(value.take(180),15).apply {
                    maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                    setOnClickListener { editPhrase(value) }
                },0,1f)
                put(chip("编辑") { editPhrase(value) },6)
                put(chip("删除",red=true) { confirm("删除这条常用语？") { p.phrases=p.phrases-value; show() } },5)
            }
        }
    }

    private fun editPhrase(old:String?) {
        val field=EditText(this).apply {
            hint="输入常用语"
            setText(old.orEmpty())
            minLines=2
            maxLines=6
            imeOptions=imeOptions or 0x1000000
            isSaveEnabled=false
        }
        val dialog=AlertDialog.Builder(this).setTitle(if(old==null) "新建常用语" else "编辑常用语")
            .setView(field).setNegativeButton("取消",null).setPositiveButton("保存",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value=field.text.toString()
            if(value.isBlank()) { field.error="请填写内容"; return@setOnClickListener }
            if(!value.fitsClipboard()) { field.error="单条限 64 KiB"; return@setOnClickListener }
            val entries=p.phrases
            if(value!=old && value in entries) { field.error="已存在相同内容"; return@setOnClickListener }
            p.phrases=if(old==null) listOf(value)+entries else entries.map { if(it==old) value else it }
            dialog.dismiss()
            show()
        }
    }

    private fun openEditor() = startActivity(Intent(this,KeyboardEditor::class.java))

    private fun closeGuide() {
        p.set("guide_v4",true)
        if(history.back()) navigate() else finish()
    }
    private fun keyboardMode(editing:Boolean=false) {
        val keepTheme=editing && (InterfaceState.owner(this)!=null || InterfaceState.mixed(this))
        card(if(keepTheme)"键盘模式" else "内置主题") {
            if(keepTheme){
                val simple=p.flag("minimal_keyboard",false)
                line {
                    button("完整",!simple){InterfaceState.changeMode(this@ControlCenter,false);show()}
                    button("极简",simple){InterfaceState.changeMode(this@ControlCenter,true);show()}
                }
                note("只切换键盘模式，保留当前主题和组件。")
            }else builtInThemes()
            if(p.flag("minimal_keyboard",false)) {
                val nine=p.flag("minimal_nine",false)
                line(4) {
                    button("26 键",!nine) { p.set("minimal_nine",false);show() }
                    button("九宫格",nine) { p.set("minimal_nine",true);show() }
                }
                val mode=p.number("minimal_theme",0)
                line(4) {
                    listOf("跟随系统","浅色","暗夜").forEachIndexed { index,title ->
                        button(title,mode==index) { p.set("minimal_theme",index);show() }
                    }
                }
            }
            note(if(p.flag("minimal_keyboard",false))
                "长按工具栏键盘图标切换布局。长按符号或表情收藏，再次长按取消。设置在下次打开键盘时生效。"
                else "使用简洁键帽和工具栏，可独立设置布局与明暗外观。完整模式的布局和主题会保留。")
        }
    }

    private fun guide(step:Int) {
        val simple=p.flag("minimal_keyboard",false)
        val headings=listOf("启用伏羲输入法","挑选输入方案","试试分词选字",if(simple) "常用按键" else "熟悉键盘手势",if(simple) "试试数字键盘" else "定制你的键盘")
        body.line(2) {
            put(label("使用引导    ${step+1} / ${headings.size}",15,accent,true),0,1f)
            put(chip("  跳过  ") { closeGuide() })
        }
        body.line(12) {
            for(i in headings.indices) addView(View(this@ControlCenter).apply {
                background=tile(if(i<=step) accent else getColor(R.color.center_progress),2)
            },LinearLayout.LayoutParams(0,dp(4),1f).apply {
                if(i>0) marginStart=dp(5)
            })
        }
        card(color=hero) {
            line {
                addView(ImageView(this@ControlCenter).apply { setImageResource(R.drawable.fuxi_mark) },
                    LinearLayout.LayoutParams(dp(48),dp(48)))
                put(label(headings[step],22,Color.WHITE,true),12,1f)
            }
            put(label(listOf("先在系统中开启键盘，再切换到伏羲。","新安装默认启用拼音和英语。勾选一个方案单独使用，勾选多个即可混输。","点词语上面的编码，切换下方候选。",if(simple) "点按即可输入，无需滑动。" else "调节上下滑距离，试试标点全半角。",if(simple) "在「主题 → 编辑」切换模式。" else "字母、数字和编辑页可以一起保存为预设。")[step],14,getColor(R.color.center_guide)),14)
        }
        when(step) {
            0 -> {
                keyboardMode()
                val manager=getSystemService(InputMethodManager::class.java)
                val enabled=manager.enabledInputMethodList.firstOrNull { it.packageName==packageName }
                val active=enabled!=null && Settings.Secure.getString(contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD)==enabled.id
                card {
                    put(label(when {
                        active -> "已就绪 · 可继续选择输入方案"
                        enabled!=null -> "已启用 · 还需切换到伏羲"
                        else -> "未启用 · 请先完成第 1 步"
                    },15,accent,true))
                    button(if(enabled!=null) "✓  已启用" else "1   打开系统输入法设置",enabled==null) {
                        startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                    }
                    button(if(active) "✓  已选中伏羲输入法" else "2   选择伏羲输入法",enabled!=null) {
                        if(enabled==null) toast("请先在系统设置中启用伏羲输入法")
                        else manager.showInputMethodPicker()
                    }
                    note("输入法可接触你输入的内容。默认本地输入。云端候选需单独启用，会发送当前编码和方案类型。个人词频和打字统计默认开启，原文样本默认关闭。")
                    toggle("开启隐私模式","private",false)
                    button("从外部数据目录恢复") { go(17) }
                }
            }
            1 -> {
                choose(files.modes(),false)
                card {
                    note("空格显示已启用的方案，如「拼音&英语」。自然码双拼用 nihk 输入「你好」。")
                    button("从 ZIP 导入 Rime 方案") { pick("import") }
                }
            }
            2 -> {
                card("点一点上面的编码") {
                    var selected=1
                    val demoView=CompositionView(this@ControlCenter,p,guideDemo=true)
                    val tip=label("",14,accent)
                    val parts=listOf(Segment("你好","nihao","pinyin"),Segment("世界","shijie","pinyin"))
                    fun update() {
                        val current=parts[selected]
                        val candidates=if(selected==0) listOf("你好","你号") else listOf("世界","时节","视界")
                        demoView.render(emptyList(),"nihaoshijie",Choices(parts,candidates.map { current.copy(text=it) }),
                            focus=selected,edit={ selected=it; update() },pick={ tip.text="选中了「${it.text}」" },
                            cancel={ selected=1; update() })
                        tip.text="当前词  ·  ${current.text}     编码  ·  ${current.code}"
                    }
                    put(demoView,10)
                    put(tip,10)
                    update()
                    note("长按编码或 × 可修改拼音。候选可左右滑动浏览。点编码向后选词，上滑切分，下滑合并。空格上屏整句，回车输入原码。可在「主题 → 编辑 → 候选栏与操作」切换单双列和动效。")
                }
                card {
                    put(EditText(this@ControlCenter).apply { hint="点这里试打"; setSingleLine() })
                    note("全拼 nihao   ·   自然码 nihk   ·   五笔 wqvb")
                }
            }
            3 -> if(simple) card("极简模式") {
                note("点工具栏的键盘图标选择 26 键或九宫格。点「中英」切换语言，点 ⇧ 切换大小写。点「123」打开数字页，点 ABC 返回字母页。")
                note("点「符号」选择标点，长按退格连续删除。输入拼音后点候选选词，空格确认，回车输入原码。")
            } else card {
                line {
                    for((drawable,text) in listOf(R.drawable.fuxi_xiantian to "先天 · 半角  , !",R.drawable.fuxi_houtian to "后天 · 全角  ，！")) {
                        put(label(text,14,accent,true).apply {
                            val icon=getDrawable(drawable)
                            icon?.setBounds(0,0,dp(28),dp(28))
                            setCompoundDrawables(icon,null,null,null)
                            compoundDrawablePadding=dp(6)
                        },0,1f)
                    }
                }
                note("点伏羲图标切换全半角。半角用 Ab 123 和英文标点，全角用 Ａｂ　１２３ 和中文标点。点右侧「中符／英符」或长按伏羲图标可单独切换标点。")
                slider("上滑灵敏度","swipe_up",1,9,5)
                slider("下滑灵敏度","swipe_down",1,9,5)
                note("越大越灵敏。之后可到「字体与布局」调整。")
                for((title,hint) in listOf(
                    "剪贴板与编辑" to "点工具栏剪贴板图标打开历史，长按打开常用语，点文本粘贴。上滑 Z 进入编辑页，点返回退出。三页都可以在「主题 → 编辑 → 本机布局编辑器」里重新布局。",
                    "英文造词" to "全键盘左滑输入小写、右滑输入大写，继续轻点拼词，空格确认英语候选。",
                    "打字日志" to "需要调整候选时，在「数据导出」开启打字日志，试打后导出 JSONL。默认关闭。",
                    "分词与锁定" to "A 左侧分词键断开编码，L 右侧锁定键固定选中的词。分词线不会上屏，锁定的词带下划线。",
                    "上滑和下滑" to "在字母键输入上标或下标，长按展开同类符号。",
                    "移动光标" to "长按空格说话，松开识别。下滑 123 打开 Unicode 与十六进制键盘。下滑逗号切换中英文。按住空格向左、右、上、下滑动可以连续移动。",
                    "表情与符号" to "上滑句号打开 Emoji，上滑逗号打开符号。点 ABC 返回。",
                    "切换方案" to "点工具栏 ↻ 强制刷新，长按重新勾选。纯血 Rime 模式下由当前方案直接处理输入。"
                )) {
                    put(label(title,16,ink,true),13)
                    note(hint)
                }
            }
            4 -> {
                card("数字键盘") {
                    note(if(!classic) "点数字输入，点 ABC 返回字母页。" else "数字键整键轻点输入，长按打开轮盘。先选内圈类别，再点外圈符号，也可以拖动后松手。")
                    put(EditText(this@ControlCenter).apply {
                        inputType=android.text.InputType.TYPE_CLASS_NUMBER
                        hint="点这里试试数字键盘"
                        setSingleLine()
                    },8)
                }
                if(!simple) card("制作预设") {
                    note("长按全键盘的 123 临时切到九宫格。要常用，选「预设 → 九宫格字母」并保存。输入 64426 试打「你好」，按大写字母方向滑动可指定单个编码。长按编码或候选栏的 × 可修改拼音。")
                    note("选中按键后可拖动、复制或修改功能。向下滚动可调整键宽、行高和留白。")
                    note("点「＋ 页面」新建页面并分配 ID，再绑定到按键或工具栏。点「预设」保存所有页面和背景图。载入后可继续编辑，点右上角「保存」应用到键盘。")
                    button("打开自定义键盘",true) { openEditor() }
                }
            }
        }
        body.line(18) {
            if(step>0) button("上一步") { go(8+step-1) }
            button(if(step==headings.lastIndex) "开始使用" else "下一步",true) { if(step==headings.lastIndex) closeGuide() else go(8+step+1) }
        }
    }
    private fun encoderLabel(id:String)=when(id) {
        "pinyin" -> "全拼"
        "wubi86" -> "五笔 86"
        "natural" -> "自然码"
        "english" -> "英文"
        "phrase" -> "旧版"
        else -> id.substringAfterLast('/')
    }
    private fun externalSettings() {
        val store=ExternalData(this)
        body.line(0) {
            put(chip(" ‹ 返回 ") { back() })
            put(label("外部数据目录",22,ink,true),14,1f)
        }
        card("整包配置 · ZIP") {
            note("包含应用设置、布局、常用语、方案、字典、个人词频和输入法模型。不含账号、密钥、剪贴历史、打字日志、离线语音插件。ZIP 未加密，请妥善保存。")
            line {
                button("导出 ZIP",true) { pick("config_out","Fuxi-配置-"+System.currentTimeMillis()+".zip") }
                button("导入 ZIP") { pick("config_in") }
            }
            button("私有云同步配置") { go(16) }
        }
        card("卸载后保留数据") {
            note("选一个独立的本地文件夹，例如 Documents/伏羲。不要选 Android/data 或共享词库目录。重装后重新选择该文件夹，再输入备份密码。")
            note("设置、键盘预设、背景、图标、词库、统计、已采集的日志、剪贴板历史、常用语、方案和模型会加密保存。登录凭据、云端 API 密钥和剪贴板密钥不随备份迁移。")
            note("数据库仍在应用内运行。每 24 小时自动备份一次，系统省电可能延后执行。也可以随时手动备份。卸载前请点立即备份并确认校验时间。")
            if(store.path.isNotEmpty()) {
                put(label(Uri.parse(store.path).lastPathSegment.orEmpty(),15,accent,true),12)
                note(store.status)
                button("立即备份并校验",true) { work("正在备份并校验…") { store.backup() } }
                button("断开目录",red=true) { confirm("停止自动备份？外部文件会保留。") {
                    work("正在断开…") { store.disconnect() }
                } }
            }
            button(if(store.path.isEmpty()) "选择目录或恢复备份" else "更换目录或恢复备份",store.path.isEmpty()) {
                action="backup_dir"
                picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
            }
        }
    }

    private fun chooseDirectory(tree:Uri) {
        val store=ExternalData(this)
        fun unlock(source:Uri?) {
            fun passwordField(title:String)=EditText(this).apply {
                hint=title
                setSingleLine()
                isSaveEnabled=false
                imeOptions=imeOptions or 0x1000000
                inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                if(android.os.Build.VERSION.SDK_INT>=26) importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            }
            val password=passwordField("独立备份密码 · 至少 8 位")
            val repeat=passwordField("再次输入密码")
            val view=column().apply {
                setPadding(dp(22),dp(12),dp(22),0)
                note(if(source==null) "请离线保存强密码，丢失后无法恢复。请勿使用登录密码或剪贴板密钥。"
                     else "只恢复自己的备份。现有本地数据、历史、方案和设置将被替换。")
                put(password,8)
                if(source==null) put(repeat,6)
            }
            val dialog=AlertDialog.Builder(this).setTitle(if(source==null) "开启加密备份" else "恢复并连接目录")
                .setView(view).setNegativeButton("取消",null)
                .setPositiveButton(if(source==null) "创建备份" else "替换并恢复",null).show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value=password.text.toString()
                if(value.isBlank() || value.length<8) { password.error="至少 8 位"; return@setOnClickListener }
                if(source==null && value!=repeat.text.toString()) { repeat.error="两次输入不一致"; return@setOnClickListener }
                dialog.dismiss()
                work(if(source==null) "正在备份并校验…" else "正在验证并恢复…") {
                    store.connect(tree,source,value)
                }
            }
        }
        work("正在检查目录…",false) {
            require(tree.toString()!=p.string("sync_tree")) { "请选择独立于共享词库的目录" }
            val copies=store.list(tree)
            withContext(Dispatchers.Main) {
                if(copies.isEmpty()) unlock(null)
                else AlertDialog.Builder(this@ControlCenter).setTitle("选择要恢复的备份")
                    .setItems(copies.map { it.first }.toTypedArray()) { _,i -> unlock(copies[i].second) }
                    .setNegativeButton("取消",null).show()
            }
        }
    }

    private var syncAddress=""
    private var syncUser=""
    private var syncProblem=""
    private fun syncSettings() {
        body.line(0) {
            put(chip(" ‹ 返回 ") { back() })
            put(label("私有云同步",22,ink,true),14,1f)
        }
        card("账号与同步") {
            val cloud=PrivateSync(this@ControlCenter)
            fun field(title:String,secret:Boolean=false)=EditText(this@ControlCenter).apply {
                hint=title
                setSingleLine()
                textSize=14f
                isSaveEnabled=false
                imeOptions=imeOptions or 0x1000000
                inputType=android.text.InputType.TYPE_CLASS_TEXT or if(secret)
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_TEXT_VARIATION_URI
                if(android.os.Build.VERSION.SDK_INT>=26) importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
                put(this)
            }
            fun probeButton(address:()->String) {
                val result=label("",14,accent)
                button("检测连接 · 不发送账号和密码") {
                    val host=address()
                    val frame=generation
                    result.setTextColor(accent)
                    result.text="正在检查 HTTPS 和登录接口…"
                    lifecycleScope.launch {
                        val check=runCatching { withContext(Dispatchers.IO) { cloud.probe(host) } }
                        if(frame!=generation) return@launch
                        result.setTextColor(if(check.isSuccess) accent else danger)
                        result.text=check.fold({ "登录接口正常 · $it ms · 未验证账号" },{ it.message ?: "检测失败" })
                    }
                }
                put(result,4)
            }
            if(p.flag("private",false)) note("隐私模式下暂停同步")
            else if(cloud.account.isEmpty()) {
                note("使用自己的 Ubuntu 服务器。词库与方案在服务器可读，剪贴板使用独立密钥端到端加密。")
                note("支持 HTTPS 域名或 IP 加端口。证书必须匹配所填地址，不用添加 /v1/。")
                val url=field("https://192.0.2.41:8788").apply { setText(syncAddress) }
                probeButton { url.text.toString() }
                val user=field("用户名").apply { setText(syncUser) }
                val password=field("登录密码",true)
                if(syncProblem.isNotEmpty()) put(label(syncProblem,14,danger),8)
                button("登录",true) {
                    val host=runCatching { CloudProtocol.syncRoot(url.text.toString()) }.getOrElse {
                        url.error=it.message
                        url.requestFocus()
                        return@button
                    }
                    url.setText(host)
                    val name=CloudProtocol.syncUser(user.text.toString())
                    val pass=password.text.toString()
                    syncAddress=host
                    syncUser=name
                    work("正在登录…") {
                        try {
                            cloud.login(host,name,pass)
                            syncProblem=""
                            syncAddress=""
                            syncUser=""
                        } catch(e:Exception) {
                            syncProblem=e.message ?: "登录失败"
                            throw e
                        }
                    }
                }
            } else {
                note(cloud.account)
                val host=cloud.account.substringAfter(" @ ")
                val name=cloud.account.substringBefore(" @ ")
                if(cloud.needsLogin) put(label("自动同步暂停 · 请重新登录",14,danger,true),8)
                probeButton { host }
                button("重新登录 · 保留密钥与同步开关") {
                    val pass=EditText(this@ControlCenter).apply {
                        hint="登录密码"
                        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                        isSaveEnabled=false
                        imeOptions=imeOptions or 0x1000000
                    }
                    AlertDialog.Builder(this@ControlCenter).setTitle(cloud.account).setView(pass)
                        .setNegativeButton("取消",null).setPositiveButton("登录") { _,_ ->
                            val value=pass.text.toString()
                            work("正在登录…") { cloud.login(host,name,value) }
                        }.show()
                }
                note("自动同步默认关闭。键盘开关、上屏和复制时检查变化，使用中每 10 秒检查一次。隐私模式暂停。方案 ZIP 仍需手动传输。")
                fun auto(title:String,enabled:Boolean,set:(Boolean)->Unit) {
                    put(Switch(this@ControlCenter).apply {
                        text=title
                        setTextColor(ink)
                        textSize=15f
                        minHeight=dp(48)
                        isChecked=enabled
                        setOnCheckedChangeListener { _,value ->
                            set(value)
                            if(value) LiveSync.trigger(this@ControlCenter)
                        }
                    },2)
                }
                auto("自动同步词频、自造词和优先级",cloud.autoWords) { cloud.autoWords=it }
                if(cloud.configured) {
                    note("开启后，复制和剪切会将最新文本加密发送到其他设备。接收会更新本机剪贴板。请留意未标记为敏感的私人内容。")
                    auto("自动同步加密剪贴板",cloud.autoClip) { cloud.autoClip=it }
                } else note("保存独立密钥后可开启剪贴板自动同步。")
                val syncInfo=label("",13,muted)
                put(syncInfo,7)
                val frame=generation
                lifecycleScope.launch {
                    while(isActive && frame==generation) {
                        syncInfo.text=when {
                            cloud.needsLogin -> "验证失败，自动同步已暂停，请重新登录"
                            cloud.enabled -> cloud.status.ifEmpty { "等待首次同步" }
                            else -> "自动同步已关闭"
                        }
                        delay(1500)
                    }
                }
                note("整包加密备份 · 含剪贴板历史、常用语、方案、个人词频和模型，上限 32 MiB。配置密码只在本机使用，请单独备份。")
                fun transferConfig(upload:Boolean) {
                    val password=EditText(this@ControlCenter).apply {
                        hint="独立配置密码 · 至少 8 位"
                        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                        imeOptions=imeOptions or 0x1000000
                        isSaveEnabled=false
                    }
                    AlertDialog.Builder(this@ControlCenter).setTitle(if(upload) "加密备份到私有云" else "恢复云端备份")
                        .setMessage(if(upload)"上传将替换云端配置，包含剪贴板历史和常用语。请先清理敏感记录。" else "将覆盖本机配置、方案、词频和常用语。若备份包含剪贴板历史，也会覆盖本机历史。")
                        .setView(password).setNegativeButton("取消",null).setPositiveButton("确认") { _,_ ->
                            val secret=password.text.toString()
                            if(secret.length<8) toast("密码至少 8 位")
                            else work("正在同步整包配置…") { ExternalData(this@ControlCenter).config(null,upload,secret) }
                        }.show()
                }
                line {
                    button("加密备份到云端") { transferConfig(true) }
                    button("下载并恢复") { transferConfig(false) }
                }
                button("合并云端词库",true) {
                    work("正在合并…",notify=false) {
                        val result=cloud.words()
                        withContext(Dispatchers.Main) { toast(result) }
                    }
                }
                line {
                    button("上传方案") { confirm("用所选 ZIP 替换云端方案？") { pick("scheme_send") } }
                    button("下载方案") { pick("scheme_get","Fuxi-Rime.zip") }
                }
                note("发送系统当前文本，接收后加入伏羲历史，置顶优先。单条限 64 KiB。两端分别填入同一密钥，本机用 Android Keystore 加密保存。密钥丢失无法恢复。")
                note("两端使用同一账号和相同口令，至少 8 个字符，建议用多个不相关的词。也支持旧版随机密钥。")
                if(cloud.configured) note("校验码  "+runCatching { cloud.keyCheck }.getOrDefault("请重新登录")+"  ·  两端一致后分别开启剪贴板同步。换密钥后请先手动发送一条新文本。")
                val key=field(if(cloud.configured) "已保存 · 输入新口令可替换" else "自定义口令或随机密钥",true)
                line {
                    button("生成密钥") {
                        val value=cloud.generate()
                        key.setText(value)
                        val dialog=AlertDialog.Builder(this@ControlCenter).setTitle("离线备份后点保存密钥")
                            .setMessage(value).setPositiveButton("知道了",null).create()
                        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                        dialog.show()
                    }
                    button("保存密钥") {
                        val value=key.text.toString().trim()
                        confirm("已备份密钥？更换后旧密文仍需要原密钥。") { work("正在保存…") { cloud.key(value) } }
                    }
                }
                val clipboard=getSystemService(android.content.ClipboardManager::class.java)!!
                if(cloud.configured) line {
                    button("发送文本") {
                        confirm("加密发送当前文本并替换云端剪贴板？旧密文会被覆盖。") {
                            val value=clipboard.safeTextItems().firstOrNull().orEmpty()
                            work("正在加密发送…") { cloud.clip(value) }
                        }
                    }
                    button("接收文本") {
                        work("正在接收…") {
                            val text=cloud.clip()
                            withContext(Dispatchers.Main) {
                                p.history.put(listOf(text),origin=cloud.receivedOrigin)
                                RecentClip.offer(text,cloud.receivedOrigin)
                            }
                        }
                    }
                }
                button("退出并清除本机密钥",red=true) {
                    confirm("确认已备份独立密钥？") { work("正在退出…") { cloud.clear() } }
                }
            }
        }
    }

    private fun learning() {
        card("本机学习") {
            toggle("隐私模式","private",false,true)
            note("开启后暂停词频学习、个人排序、打字统计和样本采集。密码和邮箱输入框直接输入。网址或浏览器搜索框可以用方案输入，不保存记录。")
            toggle("学习词频与自造词","learn")
            note("自动按编码方案切分。五笔、全拼、自然码和各导入方案独立组词，标点与英文会断开。")
            toggle("本地模型排序","model_enabled")
            toggle("在本机保存选择样本","collect_trials",false)
            line {
                button("模型推理") { go(6) }
                button("数据导出") { go(5) }
            }
        }
        card("双端同步") {
            note("与 Windows 共享拼音、五笔 86 和英语的词频、自造词及优先级。忘记操作会同步。打字日志、剪贴板和训练样本留在本机。")
            note("同步文件包含可读词条和编码。仅选择自己的私有目录，由你的文件同步工具在两端传输。打开键盘或设置时自动合并，每分钟最多一次。")
            val linked=p.string("sync_tree").isNotEmpty()
            if(linked) note(p.string("sync_status").ifEmpty { "已选择目录" })
            if(p.flag("private",false)) note("隐私模式下暂停同步")
            else {
                line {
                    button(if(linked) "更换目录" else "选择同步目录",true) {
                        confirm("允许在所选文件夹读写伏羲个人词库？请确保该目录未公开共享。") {
                            action="sync_dir"
                            picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
                        }
                    }
                    if(linked) button("立即同步") { work("正在合并词库…") { ProfileSync.sync(this@ControlCenter) } }
                }
                line {
                    button("导出词库") { pick("sync_out",ProfileSync.ANDROID) }
                    button("合并词库") { pick("sync_in") }
                }
            }
            if(linked) button("断开目录",red=true) { work("正在断开…") { ProfileSync.connect(this@ControlCenter,null) } }
        }
        card("候选优先级") {
            note("长按候选，拖到提高、降低、置顶、还原、忘记或选中。回到中心松开可取消。")
            query(this,{ db.rows("SELECT word,code,scheme,level FROM priorities ORDER BY rowid DESC LIMIT 100") }) { list ->
                if(list.isEmpty()) note("尚未手动调整")
                for((word,code,scheme,level) in list) item(word+"   ·   "+if(level=="100") "置顶" else level,code+"   ·   "+encoderLabel(scheme)) {
                    confirm("还原「$word」的优先级？") { work("正在还原…") { db.adjust(Segment(word,code,scheme),WordAction.Reset) } }
                }
                if(list.isNotEmpty()) button("还原所有优先级",red=true) {
                    confirm("还原全部候选的手动优先级？个人词频会保留。") { work("正在还原…") { db.resetPriorities() } }
                }
            }
        }
        card("个人词库") {
            val term=EditText(this@ControlCenter).apply { hint="词条或编码"; setSingleLine(); setText(search) }
            put(term,8)
            put(CheckBox(this@ControlCenter).apply { text="只看自造词"; isChecked=custom
                setOnCheckedChangeListener { _,v -> custom=v; search=term.text.toString(); show() }
            })
            button("查询词库",true) { search=term.text.toString().trim(); show() }
            val word=search
            val condition=if(custom) " AND custom=1" else ""
            query(this,{
                db.rows("SELECT word,code,mode,n,custom,scheme FROM words WHERE (instr(word,?)>0 OR instr(code,?)>0)$condition ORDER BY n DESC LIMIT 100",word,word)
            }) { list ->
                if(list.isEmpty()) note("暂无匹配词条。选择过的词会在这里显示。")
                else note("按词频显示前 100 条，轻点词条可忘记。")
                for(r in list) item(r[0]+"   ·   "+r[3]+" 次",r[1]+"   ·   "+encoderLabel(r[5])+when(r[4]) {
                    "1" -> "  自造词"
                    "2" -> "  旧版来源不明，已停用"
                    else -> ""
                }) {
                    confirm("忘记「${r[0]}」的个人词频？") {
                        work("正在更新…") { db.writableDatabase.delete("words","word=? AND code=? AND mode=?",arrayOf(r[0],r[1],r[2])) }
                    }
                }
            }
        }
        card {
            button("清空个人词库",red=true) {
                confirm("清空所有词频和自造词？此操作无法撤销。") {
                    work("正在清空…") { db.writableDatabase.delete("words",null,null) }
                }
            }
        }
    }
    private fun changeSampleLimit(kind:String,title:String,limit:Int) {
        val field=EditText(this).apply {
            inputType=android.text.InputType.TYPE_CLASS_NUMBER
            setText(limit.toString())
            selectAll()
        }
        val dialog=AlertDialog.Builder(this).setTitle("$title · 收集上限")
            .setMessage("可填 1 至 100 万条，填 0 不限量。达到上限后，最早的记录会被替换。")
            .setView(field).setNegativeButton("取消",null).setPositiveButton("保存",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n=field.text.toString().toIntOrNull()
            if(n==null || n !in 0..1_000_000) {
                field.error="请输入 0 至 1000000 的整数"
                return@setOnClickListener
            }
            dialog.dismiss()
            fun applyLimit() = work("正在调整收集上限…") { db.setSampleLimit(kind,n) }
            if(n>0 && (limit==0 || n<limit))
                confirm("$title 只保留最近 $n 条，超出的旧记录会被删除。需要留存请先导出。") { applyLimit() }
            else if(n!=limit) applyLimit()
        }
    }

    private fun samples() {
        card("备份与迁移") {
            item("私有云同步","登录 · 词库、方案和加密剪贴板") { go(16) }
            item("配置导入导出 · 外部数据目录",ExternalData(this@ControlCenter).status.ifEmpty { "配置 ZIP · 每日备份 · 手动恢复" }) { go(17) }
        }
        card("本机收集") {
            note("三类记录默认关闭，分别设置上限。文件含输入原文，请在分享前检查。不限量会持续占用存储空间。")
            note("每类默认按 16 MiB 自动清理，超出后保留最近约 90%。按条数和按大小同时设置时，先达到的上限生效。")
            line {
                button("刷新用量") { show() }
                button("清空所有日志",red=true) {
                    confirm("清除三类本机记录并回收空间？保留已学词频和导出文件。") {
                        work("正在清理…") { db.clearLogs() }
                    }
                }
            }
        }
        for((kind,title,key) in listOf(Triple("typing","打字日志","typing_log"),
            Triple("trials","选择样本","collect_trials"),Triple("sentences","上屏整句","collect_sentences"))) {
            card(title) {
                toggle(when(kind) {
                    "typing" -> "记录打字日志"
                    "trials" -> "保存编码、候选和选择"
                    else -> "保存上屏整句"
                },key,false)
                if(kind=="typing") note("包括时间、方案、编码、候选、输出、耗时、退格与全半角状态。不记录密码、隐私输入、禁止学习的输入框、剪贴板和自定义固定文字。")
                query(this,{ db.rows("SELECT n,cap,bytes,mib FROM sample_limits JOIN sample_sizes USING(kind) WHERE kind=?",kind) }) { list ->
                    val (count,cap,bytes,mib)=list.single()
                    val usage="%.2f MiB".format(bytes.toLong()/1048576.0)
                    val mode=if(mib!="0") "超过 $mib MiB 自动清理" else if(cap=="0") "仅手动清理" else "仅按条数清理"
                    item(mode,"已用 $usage · 点此更改清理方式") {
                        val sizes=listOf(0,1,5,16,32,64,128,256)
                        val labels=sizes.map { if(it==0) "仅手动清理（取消条数上限）" else "自动清理 · $it MiB" }
                        AlertDialog.Builder(this@ControlCenter).setTitle(title)
                            .setItems(labels.toTypedArray()) { _,index ->
                                val size=sizes[index]
                                confirm(if(size==0) "手动清理会持续占用空间，确定取消自动清理？" else "设置为 $size MiB？超出时会立即删除最旧记录。") {
                                    work("正在调整清理方式…") { db.retention(kind,size) }
                                }
                            }.show()
                    }
                    val limit=cap.toInt()
                    val caption=if(limit==0) "不限量" else "$limit 条"
                    item("收集上限 · $caption","已保存 $count 条 · 点此调整") { changeSampleLimit(kind,title,limit) }
                    if(count!="0") line {
                        button(if(kind=="typing") "导出打字日志" else "导出 JSONL",true) {
                            pick(kind,if(kind=="typing") "fuxi-typing-${System.currentTimeMillis()}.jsonl" else "fuxi-$kind.jsonl")
                        }
                        button("清空",red=true) {
                            confirm("删除全部$title？已导出的文件会保留。") {
                                work("正在清空…") { db.writableDatabase.delete("samples","kind=?",arrayOf(kind)) }
                            }
                        }
                    }
                }
            }
        }
    }
    private fun writingSettings() {
        val ai=WritingTools(this)
        body.line(0) {
            put(chip(" ‹ 返回 ") { back() })
            put(label("AI 服务",21,ink,true),12,1f)
        }
        fun LinearLayout.field(title:String,value:String="",secret:Boolean=false,multi:Boolean=false):EditText {
            put(label(title,13,muted),8)
            return EditText(this@ControlCenter).apply {
                textSize=14f
                setTextColor(ink)
                isSaveEnabled=false
                inputType=android.text.InputType.TYPE_CLASS_TEXT or when {
                    secret -> android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    multi -> android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    else -> android.text.InputType.TYPE_TEXT_VARIATION_URI
                }
                imeOptions=imeOptions or 0x1000000
                if(!multi) setSingleLine() else { minLines=2;maxLines=6 }
                if(android.os.Build.VERSION.SDK_INT>=26) importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
                setText(value)
                put(this)
            }
        }
        val profiles=AiProfiles(this)
        card("服务与密钥"){
            note("默认服务用于主题工作室、候选重排与下一词预测。原有独立设置保留。关联后跟随默认模型和密钥，手动保存模型可单独覆盖。更换地址必须重新关联。")
            note("工作室 · "+(profiles.url(profiles.studio).ifEmpty { "未配置" }))
            note("润色 · "+(if(ai.linked)"关联默认密钥" else if(ai.hasPolish)"独立密钥" else "未配置"))
            note("云候选 · "+when(p.string("cloud_key")){"@default"->"关联默认密钥";""->"未配置";else->"独立密钥"})
        }
        for(slot in listOf("default","studio","rank","predict")){
            val common=slot=="default"
            card(if(common)"默认 AI 服务" else if(slot=="rank")"候选重排 · 独立服务" else if(slot=="predict")"下一词预测 · 独立服务" else "主题工作室 · 独立服务"){
                note(if(common)"主题工作室默认使用此服务。润色和云候选可分别关联。地址变更后需重新关联，不会跨地址使用密钥。"
                    else "不设置时沿用默认服务。首次填写相同地址和独立模型时，密钥留空可关联默认密钥。")
                val url=field("HTTPS · Chat Completions",profiles.url(slot))
                val model=field("模型",profiles.model(slot))
                val key=field("API 密钥 · 原地址留空沿用",secret=true)
                providers.chunked(2).forEach { pair ->
                    line { for(provider in pair)button(provider.title){
                        url.setText(provider.endpoint);model.setText(provider.model);key.text.clear()
                    } }
                }
                if(common)note("保存或清除默认服务后，重排、预测联网及已关联的云候选会关闭，请按需重新开启。")
                line {
                    button("保存",true){
                        val values=listOf(url,model,key).map { it.text.toString().trim() }
                        work("正在加密保存…"){profiles.save(slot,values[0],values[1],values[2])}
                    }
                    button(if(common)"清除默认服务" else "恢复默认服务"){
                        confirm("移除此服务的本地配置？"){profiles.clear(slot);show()}
                    }
                }
            }
        }
        card {
            button((if(expandCloud) "收起" else "展开")+"云端候选 · "+if(p.flag("cloud_on",false)) "已开启" else "已关闭") {
                expandCloud=!expandCloud;show()
            }
        }
        if(expandCloud) cloudSettings()
        card("语音输入 · 长按空格或下滑 Shift") {
            if(profiles.url()==SpeechProtocol.addresses[2])button("千问语音关联默认密钥"){
                confirm("替换千问语音的密钥？识别模型和录音权限保持独立。"){
                    work("正在关联…"){ai.linkSpeech()}
                }
            }
            toggle("语音波形和 AI 润色动效","ai_motion")
            note("长按空格说话，松开自动识别。云端模式松开会发送本次录音。画圈或下滑 Shift 时手动停止。预览后点插入。密码框和隐私模式禁用。")
            if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                button("授权使用麦克风",true) { microphone.launch(android.Manifest.permission.RECORD_AUDIO) }
            item("画手势","配置圆形、三角形、方框的操作") { candidateTab=2;go(13) }
            val choice=Spinner(this@ControlCenter)
            choice.adapter=ArrayAdapter(this@ControlCenter,android.R.layout.simple_spinner_dropdown_item,SpeechProtocol.names)
            choice.setSelection(ai.provider)
            put(choice,10)
            val installed=hasOfflineSpeech()
            val description=label("",13,muted)
            put(description,6)
            val key=field("所选服务 API 密钥 · 已保存时留空沿用",secret=true)
            val model=field("千问识别模型",ai.qwen)
            choice.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent:AdapterView<*>?) {}
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                    key.text.clear()
                    key.isEnabled=position!=0
                    model.isEnabled=position==2
                    key.hint=if(ai.has(position)) "已保存" else if(position==0) "离线识别无需密钥" else "请填写对应服务密钥"
                    description.text=when(position) {
                        0 -> if(installed) "已安装离线中文插件 · 本机识别" else "需从发布页单独安装或升级伏羲离线语音插件 1.1，内含 Vosk 框架和中文模型。"
                        1 -> "DeepSeek ASR · 上传完整 WAV，最长 120 秒"
                        2 -> "千问 ASR · 阿里云百炼北京地域密钥"
                        else -> "豆包录音文件识别极速版 · 新版填 API Key，旧版填 AppID:AccessToken"
                    }
                }
            }
            note("未单独配置时，留空仅可关联地址完全相同的默认密钥。云端识别会把本次录音发送给所选服务，可能产生费用。应用不保存录音。")
            line {
                button("保存语音设置",true) {
                    val id=choice.selectedItemPosition
                    val token=key.text.toString().trim()
                    val name=model.text.toString().trim()
                    work("正在保存…") { ai.voice(id,token,name) }
                }
                button("获取离线插件") {
                    startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/cniv14/fuxi/releases/tag/v0.2.0-alpha.24")))
                }
            }
        }
        card("AI 润色 · 下滑退格") {
            note("先选中文字，未选择时取光标前的当前段落。确认后发送原文、提示词及保存的风格示例，预览后再替换。下滑 Z（Undo）撤销。点「加上文」可带入当前输入会话上次润色结果的末尾 2000 字，关闭键盘后清空。")
            if(profiles.url().isNotEmpty())button("关联默认服务 · "+profiles.model()){
                confirm("替换润色服务为 "+profiles.url()+" 并使用默认密钥？"){work("正在关联…"){ai.linkPolish()}}
            }
            val url=field("兼容 Chat Completions 的 HTTPS 地址",ai.endpoint)
            val model=field("模型或推理接入点 ID",ai.model)
            val key=field(if(ai.hasPolish) "密钥 · 同地址留空沿用" else "润色 API 密钥",secret=true)
            line {
                fun LinearLayout.preset(title:String,address:String,id:String)=button(title) {
                    url.setText(address);model.setText(id);key.text.clear()
                }
                preset("DeepSeek","https://api.deepseek.com/v1/chat/completions","deepseek-flash")
                preset("千问",providers.first().endpoint,"qwen-plus")
                preset("豆包","https://ark.cn-beijing.volces.com/api/v3/chat/completions","")
            }
            val system=field("系统提示词",ai.prompt,multi=true)
            val style=field("个人风格提示词",ai.style,multi=true)
            note("在润色预览中点「记风格」收藏自己写的原文。最多 6 条，每条取前 500 字，加密保存在本机，每次润色会发给你设置的模型。")
            if(ai.count>0) {
                line {
                    button("查看示例 · "+ai.count) {
                        lifecycleScope.launch {
                            val samples=withContext(Dispatchers.IO) { ai.examples() }
                            AlertDialog.Builder(this@ControlCenter).setMessage(samples.joinToString("\n\n")).setPositiveButton("关闭",null).show()
                        }
                    }
                    button("学习风格") {
                        confirm("将已保存示例发给已保存的润色模型提炼风格？结果会填入个人提示词，点保存后生效。") {
                            lifecycleScope.launch {
                                val result=runCatching { withContext(Dispatchers.IO) { ai.polish(ai.examples().joinToString("\n\n"),true) } }
                                result.onSuccess { style.setText(it);toast("已填入，检查后保存") }.onFailure { toast(it.message ?: "学习失败") }
                            }
                        }
                    }
                    button("清空示例",red=true) { confirm("清除保存的风格示例？") { ai.forget();show() } }
                }
            }
            button("保存润色设置",true) {
                val values=listOf(url,model,key,system,style).map { it.text.toString().trim() }
                work("正在保存…") { ai.save(values[0],values[1],values[2],values[3],values[4]) }
            }
            button("清除语音与润色配置",red=true) {
                confirm("移除本机 API 密钥、提示词和风格示例？") { ai.clear();show() }
            }
        }
    }

    private fun cloudSettings() {
        val configured=p.string("cloud_key").isNotEmpty()
        val enabled=p.flag("cloud_on",false)
        card("仅在点选后上屏") {
            val shared=AiProfiles(this@ControlCenter)
            if(shared.url().isNotEmpty())button("关联默认服务 · "+shared.model()){
                confirm("替换候选服务为 "+shared.url()+" 并关闭云候选，之后需手动启用。"){
                    work("正在关联…"){CloudService.link(p)}
                }
            }
            note("会将输入停顿 0.6 秒后的 3 至 48 位小写字母编码及方案类型发送给所选服务，可能产生费用。编码也可能含有私人信息。")
            note("不发送输入框上文、剪贴板、日志、已锁定的词和本地候选。密码、网址、隐私模式、英文直输和手动切分时不请求。服务端可能保存请求。")
            if(configured) {
                put(label(CloudService.model(p),16,accent,true),12)
                note(p.string("cloud_url"))
                button(if(enabled) "关闭云端候选" else "启用云端候选",!enabled) {
                    if(enabled) { CloudService.enableSuggestions(p,false); show() }
                    else confirm("允许向 "+java.net.URI(p.string("cloud_url")).host+" 发送当前编码和方案类型？可随时关闭。") {
                        CloudService.enableSuggestions(p,true)
                        show()
                    }
                }
                if(enabled) button("用 nihao 测试连接") {
                    lifecycleScope.launch {
                        try {
                            val grant=CloudService.ticket(p,test=true) ?: return@launch toast("云端候选已关闭或处于无痕模式")
                            val words=CloudService.suggest(p,"nihao",listOf("白霜全拼"),grant)
                            if(!grant.valid())return@launch
                            toast(if(words.isEmpty()) "已连接，模型未返回有效候选" else words.joinToString("  ") { it.text })
                        } catch(e:CancellationException) { throw e }
                          catch(_:Exception) { toast("连接失败，请检查网络、模型名和密钥") }
                    }
                }
            } else note("先选择预设并保存自己的密钥，再开启云端候选。离线候选始终可用。")
        }
        card("接口预设") {
            fun field(title:String,value:String,secret:Boolean=false)=EditText(this@ControlCenter).apply {
                setSingleLine()
                hint=title
                textSize=14f
                isSaveEnabled=false
                inputType=android.text.InputType.TYPE_CLASS_TEXT or (if(secret) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else android.text.InputType.TYPE_TEXT_VARIATION_URI)
                imeOptions=imeOptions or 0x1000000
                if(secret && android.os.Build.VERSION.SDK_INT>=26)importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
                setText(value)
            }
            val url=field("HTTPS 地址",p.string("cloud_url",providers.first().endpoint))
            val model=field("模型名称",CloudService.model(p).ifEmpty { providers.first().model })
            val key=field(if(configured) "留空沿用当前地址的密钥" else "API 密钥","",true)
            providers.chunked(2).forEach { pair ->
                line { for(provider in pair) button(provider.title) {
                    url.setText(provider.endpoint)
                    model.setText(provider.model)
                    key.text.clear()
                } }
            }
            put(label("Chat Completions 地址",13,muted),12)
            put(url)
            put(label("模型名称",13,muted),8)
            put(model)
            put(label("API 密钥",13,muted),8)
            put(key)
            note("使用 Android Keystore 加密密钥。更换服务地址须重新填写。保存配置后需再次启用。")
            button("保存配置",true) {
                val address=url.text.toString().trim()
                val id=model.text.toString().trim()
                val token=key.text.toString().trim()
                work("正在保存…",false) {
                    try { CloudService.save(p,address,id,token) }
                    catch(_:Exception) { error("请检查 HTTPS 地址、模型名称和对应密钥") }
                }
            }
            if(configured) button("删除云端配置",red=true) {
                confirm("关闭云端候选并移除本机保存的密钥和接口地址？") { CloudService.clear(p); show() }
            }
        }
    }

    private var expandCloud=false
    private fun chooseDownload(){
        val busy=AlertDialog.Builder(this).setTitle("GitHub 模型库")
            .setView(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate=true })
            .setNegativeButton("取消",null).show()
        val task=lifecycleScope.launch {
            try {
                val entries=withContext(Dispatchers.IO){LanguageDownload.list()}
                check(entries.isNotEmpty()){"暂无可用模型"}
                busy.dismiss()
                val labels=entries.map { entry ->
                    val installed=File(files.langDir,entry.name).exists()
                    entry.name.removeSuffix(".fxlm")+" · %.2f MiB".format(entry.size/1048576.0)+if(installed)"  已安装" else ""
                }
                AlertDialog.Builder(this@ControlCenter).setTitle("下载并启用")
                    .setItems(labels.toTypedArray()){_,index ->
                        val entry=entries[index]
                        if(File(files.langDir,entry.name).exists())toast("已安装，请在本地列表选择")
                        else downloadLanguage(entry)
                    }.setNegativeButton("取消",null).show()
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){toast("获取模型失败 · "+e.message.orEmpty().take(80))}
            finally {busy.dismiss()}
        }
        busy.setOnCancelListener{task.cancel()}
        busy.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{busy.cancel()}
    }

    private fun downloadLanguage(entry:LanguageDownload.Entry){
        val bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { max=100 }
        val status=TextView(this).apply { text="正在连接 GitHub…" }
        val box=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(24),dp(16),dp(24),0)
            addView(bar)
            addView(status)
        }
        val dialog=AlertDialog.Builder(this).setTitle(entry.name.removeSuffix(".fxlm"))
            .setView(box).setNegativeButton("取消",null).create()
        dialog.show()
        val task=lifecycleScope.launch {
            val folder=files.langDir.apply{mkdirs()}
            var tmp:File?=null
            try {
                val part=File.createTempFile("download-",".part",folder)
                tmp=part
                withContext(Dispatchers.IO){
                    val job=currentCoroutineContext()
                    var previous=-1
                    LanguageDownload.fetch(entry,part){ bytes ->
                        job.ensureActive()
                        val percent=(bytes*100/entry.size).toInt()
                        if(percent!=previous){
                            previous=percent
                            bar.post {
                                bar.progress=percent
                                status.text=if(percent==100)"正在校验…" else
                                    "%d%%   %.2f / %.2f MiB".format(percent,bytes/1048576.0,entry.size/1048576.0)
                            }
                        }
                    }
                    job.ensureActive()
                    OfflineLM.verify(part)
                }
                val target=File(folder,entry.name)
                check(!target.exists() && part.renameTo(target)){"请检查同名模型或剩余空间"}
                p.set("lang_file",target.name)
                if(!p.localLang)p.set("predict_mode","offline")
                p.set("next_enabled",true)
                p.set("model_enabled",true)
                show()
                toast("模型已启用")
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){toast("下载失败 · "+e.message.orEmpty().take(80))}
            finally { tmp?.delete();dialog.dismiss() }
        }
        dialog.setOnCancelListener{task.cancel()}
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{dialog.cancel()}
    }

    private fun LinearLayout.llmBackend(predict:Boolean){
            val feature=if(predict)"预测" else "重排"
            val modeKey=if(predict)"predict_mode" else "rank_mode"
            val limitKey=if(predict)"predict_limit" else "rank_limit"
            val ai=AiProfiles(this@ControlCenter)
            fun consent(on:Boolean)=if(predict)ai.predictConsent(on) else ai.rankConsent(on)
            val slot=if(predict)ai.predictSlot else ai.rankSlot
            val endpoint=runCatching { CandidateRank.endpoint(ai.url(slot)) }.getOrDefault("")
            val mode=p.string(modeKey,"local")
            val url=ai.url(slot)
            val model=ai.model(slot)
            val allowed=(if(predict)ai.predictGrant else ai.rankGrant)!=null
            val local=if(predict)mode in listOf("offline","offline_auto","shared") else mode=="shared"
            val auto=mode=="offline_auto" || mode=="auto"
            val traditional=mode in listOf("local","")
            fun select(value:String){
                p.set(modeKey,value)
                p.set(if(predict)"next_enabled" else "model_enabled",true)
                if(predict && value.startsWith("offline")){ p.set("model_enabled",true); if(!local)p.set("predict_limit",4) }
                show()
            }
            line {
                button("N-gram",traditional){select("local")}
                put(chip("Transformer",!traditional && !auto){select(if(predict && (local || traditional))"offline" else if(local)"shared" else "llm")},7,1.55f)
                button("自动",auto){select(if(predict && (local || traditional))"offline_auto" else "auto")}
            }
            if(traditional)return
            if(predict)line {
                button("本地",local){select(if(auto)"offline_auto" else "offline")}
                button("云端",!local){select(if(auto)"auto" else "llm")}
            } else {
                if(files.predictor(p.string("next_model"))!=null)line {
                    button("本地 FXT",local){select("shared")}
                    button("云端",!local){select("llm")}
                }
                if(local)return
            }
            if(auto)slider(if(local && predict)"输入中启用模型的字数（上屏后始终预测）" else "自动切换阈值（光标前字数）",limitKey,1,128,if(local)4 else 48)
            if(local){
                val active=files.language(p.string("lang_file"))
                line {
                    button("下载模型"){chooseDownload()}
                    button("导入模型"){pick("fxlm")}
                }
                for(file in files.langDir.listFiles().orEmpty().filter{it.extension=="fxlm"}.sortedBy{it.name}){
                    line {
                        put(chip(file.nameWithoutExtension,file==active && mode!="shared"){p.set("lang_file",file.name);select(if(auto)"offline_auto" else "offline")},0,3.5f)
                        button("删除",red=true){ confirm("删除 "+file.name+"？"){
                            if(file.delete()){
                                if(active==file)p.set("lang_file","")
                                lifecycleScope.launch(Dispatchers.IO){OfflineLM.release()}
                            }else toast("删除失败")
                            show()
                        } }
                    }
                }
                if(active!=null && mode!="shared"){
                    toggle("神经译码搜索（实验）","lang_search",false,true)
                    toggle("收集上屏整句","collect_sentences",false,true)
                    button("训练个人模型"){
                        confirm("读取最近的上屏整句，在本机训练最多 2048 个位置。个人模型可能记住原文，请勿分享。保留当前模型并另存。"){
                            work("正在本机微调 FuxiLang…"){
                                val lines=db.rows("SELECT line FROM samples WHERE kind='sentences' ORDER BY rowid DESC LIMIT 2048")
                                    .mapNotNull { row->runCatching{org.json.JSONObject(row.first()).optString("committed")}.getOrNull() }
                                val stamp=java.text.SimpleDateFormat("yyMMdd-HHmmss",java.util.Locale.US).format(java.util.Date())
                                val name="个人-$stamp-"+active.name.removePrefix("个人-").takeLast(44)
                                withContext(Dispatchers.Default){
                                    OfflineLM.train(active,File(files.langDir,name),lines)
                                }
                            }
                        }
                    }
                }
                return
            }
            item(model.ifEmpty { "配置 AI 服务" },endpoint){go(18)}
            note(if(predict)"需支持 Completions · top_logprobs" else "需支持 Completions · echo 和 token_logprobs")
            button(if(allowed)"关闭联网$feature" else "允许联网$feature",allowed){
                if(allowed){consent(false);show()}
                else if(endpoint.isEmpty()){toast("请先配置 AI 服务");go(18)}
                else confirm("允许使用该服务的密钥向 $endpoint（$model）发送光标前当前行最多 128 个字符${if(predict)"" else "及最多 8 个中文候选"}？内容可能涉及隐私。与云候选独立，可随时关闭。"){
                    if(slot==(if(predict)ai.predictSlot else ai.rankSlot) && url==ai.url(slot) && model==ai.model(slot))consent(true)
                    show()
                }
            }
    }

    private fun models() {
        card("上屏后预测"){
            toggle("启用下一词预测","next_enabled",true,true)
            llmBackend(true)
            if(p.string("predict_mode") !in listOf("offline","offline_auto","shared"))return@card
            val selected=if(p.string("predict_mode")=="shared")p.string("next_model") else ""
            val ids=files.predictors.listFiles().orEmpty().filter { it.isFile && it.extension=="bin" }.map { it.name }.sorted()
            for(id in ids){
                val title=id.removeSuffix(".bin")
                button(title+if(id==selected) "  ✓" else "",id==selected){
                    p.set("next_model",id);p.set("predict_mode","shared");p.set("next_enabled",true);show()
                }
                if(id.endsWith(".bin")) button("删除 $title",red=true){
                    confirm("删除这个已导入的预测模型？") {
                        val removed=ModelFiles.predictors.remove(File(files.predictors,id)) {
                            if(p.string("next_model")==id){
                                p.set("next_model","")
                                if(p.string("predict_mode")=="shared")p.set("predict_mode","local")
                                if(p.string("rank_mode")=="shared")p.set("rank_mode","local")
                            }
                        }
                        if(!removed)toast("删除失败，已保留模型选择")
                        show()
                    }
                }
            }
            button("导入 FXT"){pick("predictor")}
        }
        card {
            item("云端候选",if(p.flag("cloud_on",false)) "已开启" else "已关闭"){expandCloud=true;go(18)}
        }
        card("模型排序") {
            toggle("启用模型排序","model_enabled",true,true)
            toggle("单字使用传统译码","traditional_single",true)
            if(p.localLang)return@card
            llmBackend(false)
            if(p.modelId.endsWith(".bin"))toggle("GPU 加速","gpu",false,true)
            val ids=files.models.listFiles().orEmpty().filter { it.extension=="bin" }.map { it.name }
            for(id in ids) {
                val title=id.removeSuffix(".bin")
                button(title+if(id==p.modelId) "  ✓" else "",id==p.modelId) {
                    p.set("model",id); p.set("model_enabled",true); show()
                }
                if(id!="builtin") button("删除 $title",red=true) {
                    confirm("删除这个已导入的模型？") {
                        val removed=ModelFiles.ranking.remove(File(files.models,id)) {
                            if(p.modelId==id) p.set("model","builtin")
                        }
                        if(!removed)toast("删除失败，已保留模型选择")
                        show()
                    }
                }
            }
            button("导入 BIN 或 NPZ 模型") { pick("model") }
        }
        card("自动释放") {
            slider("收起键盘后等待秒数","release",0,3600,60)
        }
    }
    private fun english() {
        val selected=p.number("english_case",4)
        val examples=listOf("GitHub","GITHUB","github","Github","gitHub")
        card("上屏预览") {
            put(label("gitHub   →   "+examples[selected],24,accent,true),12)
            note("应用于伏羲混输和英文方案里的英文候选。纯血 Rime 按原生方案输出。")
        }
        card("英文候选大小写") {
            listOf("词库原样","仅大写","仅小写","首字母大写","跟随输入").forEachIndexed { i,name ->
                button(name+"     "+examples[i],i==selected) { p.set("english_case",i); show() }
            }
        }
    }
    private fun keyStatistics(range:Timeline.Range) {
        val layout=CustomLayout.read(p.string("key_layout"))
        val pages=layout.heatPages()
        val selectedTab=heatTab ?: if(p.flag("minimal_keyboard",false)) {
            val active=CustomLayout.forInput("",true,p.flag("minimal_nine",false)).letters
            pages.indexOfLast { it.keys==active }
        } else 0
        val current=pages[selectedTab].keys
        val kind=pages[selectedTab].kind
        val titles=files.modes().associate { it.key to it.label }
        card("按键热力图") {
            for(group in pages.indices.chunked(4)) line {
                for(i in group) button(pages[i].title,i==selectedTab) { heatTab=i; show() }
            }
            query(this,{ db.rows("SELECT label,sum(n) FROM ranks WHERE day>=? AND day<? AND kind=? GROUP BY label",
                range.start,range.end,kind) }) { rows ->
                val counts=rows.associate { it[0] to it[1].toLong() }
                val peak=counts.values.maxOrNull() ?: 0L
                val total=counts.values.sum()
                val grid=KeyboardGrid(this@ControlCenter,current)
                val detail=label("",15,ink,true).apply {
                    background=tile(pale,12)
                    gravity=Gravity.CENTER
                    setPadding(dp(6),dp(9),dp(6),dp(9))
                    visibility=View.GONE
                }
                var selected:View?=null
                for((r,row) in current.rows.withIndex()) for((c,key) in row.keys.withIndex()) {
                    val count=counts[Position(r,c).slotId()] ?: 0L
                    val color=heatScale[heatLevel(count,peak)]
                    val foreground=if(ColorUtils.calculateContrast(Color.BLACK,color)>=4.5) Color.BLACK else Color.WHITE
                    val name=key.caption.ifEmpty { Bindings.name(key.main,titles) }
                    val face=if(key.caption.isEmpty() && key.main!=" ") Bindings.face(key.main,titles) else name
                    val card=label(face,14,foreground,true).apply {
                        gravity=Gravity.CENTER
                        includeFontPadding=false
                        maxLines=if(face.length<3) 2 else 1
                        ellipsize=android.text.TextUtils.TruncateAt.END
                        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                            this,8,17,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                        background=tile(color,7)
                    }
                    grid.addView(FrameLayout(this@ControlCenter).apply {
                        val pad=dp(1)
                        setPadding(pad,pad,pad,pad)
                        addView(card,FrameLayout.LayoutParams(-1,-1))
                        contentDescription="$name，$count 次"
                        setOnClickListener {
                            val close=selected===card
                            (selected?.background as? GradientDrawable)?.setStroke(0,0)
                            selected=if(close) null else card
                            detail.visibility=if(close) View.GONE else View.VISIBLE
                            if(!close) {
                                (card.background as GradientDrawable).setStroke(dp(2),foreground)
                                val percent="%.1f".format(100.0*count/total.coerceAtLeast(1))
                                detail.text="$name    ·    $count 次    ·    本页 $percent%"
                            }
                        }
                    })
                }
                addView(grid,LinearLayout.LayoutParams(-1,dp(if(current.boxes!=null) 204 else 48*current.rows.size)).apply { topMargin=dp(10) })
                line(9) {
                    put(label("0 次",12,muted))
                    addView(View(this@ControlCenter).apply {
                        background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,heatScale).apply {
                            cornerRadius=dp(6).toFloat()
                        }
                    },LinearLayout.LayoutParams(0,dp(12),1f).apply { marginStart=dp(8) })
                    put(label(if(peak>0) "最多 $peak 次" else "高频",12,muted),8)
                }
                put(detail,10)
                note(if(total>0) "本页共 $total 次，按相对频率分为 256 级。蓝色表示未按，黑色表示最多。点按查看次数与占比。"
                    else "此时段没有按键记录。启用统计后开始计数，旧版上屏记录不会折算为按键。")
                note("按物理位置统计，滑动和长按均计一次。按键排布不同的预设分开计算。")
            }
        }
    }

    private fun statistics() {
        val range=timeline.range()
        card {
            toggle("记录打字统计","stats")
            line {
                listOf("日","周","月","年","全部").forEachIndexed { i,name ->
                    button(name,i==range.period) { timeline.period=i; show() }
                }
            }
            line {
                put(label(range.name,15,accent,true),0,1f)
                if(range.period!=4) put(chip("  ‹  ") { timeline.move(-1); show() })
                put(chip(" 今天 ") { timeline.today(); show() },6)
                if(range.period!=4) put(chip("  ›  ") { timeline.move(1); show() },6)
            }
        }
        keyStatistics(range)
        card("输入概览") {
            query(this,{ db.rows("SELECT * FROM hours WHERE hour>=? AND hour<? ORDER BY hour",range.start,range.end) }) { rows ->
                val total=Timeline.Counts()
                val r=if(range.period==4) range.copy(labels=rows.map { it[0].take(4) }.distinct()) else range
                val buckets=r.labels.map { Timeline.Counts() }
                for(row in rows) {
                    total.add(row)
                    buckets.getOrNull(r.index(row[0]))?.add(row)
                }
                val metric=timeline.metric
                val names=listOf("上屏字数","活跃字速","平均码长","有效时间")
                for(i in 0..1) line {
                    for(k in i*2..i*2+1) button(names[k]+"\n"+total.text(k),metric==k) { timeline.metric=k; show() }
                }
                val v=total.values
                note("${v[2]} 次上屏   ·   ${v[1]} 码   ·   ${v[5]} 次回删")
                note("只统计通过候选上屏的文字。相邻按键间隔超过 5 秒不计入有效时间。")
                val peak=buckets.maxOfOrNull { it.value(metric) } ?: 0.0
                if(peak>0) {
                    put(label(names[metric]+"趋势",16,ink,true),18)
                    val chart=LinearLayout(this@ControlCenter).apply { gravity=Gravity.BOTTOM }
                    buckets.forEachIndexed { i,b ->
                        val height=(110*b.value(metric)/peak).toInt()
                        chart.addView(View(this@ControlCenter).apply {
                            background=tile(if(height>0) accent else pale,4)
                            contentDescription=r.labels[i]+" "+b.text(metric)
                            setOnClickListener { toast(contentDescription.toString()) }
                        },LinearLayout.LayoutParams(0,dp(height.coerceAtLeast(3)),1f).apply { setMargins(dp(1),0,dp(1),0) })
                    }
                    put(chart,12)
                    line {
                        put(label(r.labels.first(),12,muted),0,1f)
                        put(label("点柱子查看数值",12,muted),4)
                        put(label(r.labels.last(),12,muted).apply { gravity=Gravity.END },4,1f)
                    }
                }
            }
        }
        for((id,title) in listOf("char" to "常用字","word" to "常用词","scheme" to "方案分布")) {
            card(title) {
                query(this,{ db.rows("SELECT label,sum(n) FROM ranks WHERE day>=? AND day<? AND kind=? GROUP BY label ORDER BY sum(n) DESC LIMIT 10",range.start,range.end,id) }) { rows ->
                    if(rows.isEmpty()) note("这段时间没有记录")
                    rows.forEach { (value,count) ->
                        line {
                            val label=if(id=="scheme") mapOf("natural" to "自然码双拼","pinyin" to "白霜拼音","wubi86" to "五笔 86","english" to "英文","phrase" to "自造词","raw" to "原文")[value] ?: encoderLabel(value) else value
                            put(label(label),0,1f)
                            put(label("$count 次",14,accent))
                        }
                    }
                }
            }
        }
        card {
            button("刷新") { show() }
            button("清空全部统计",red=true) {
                confirm("删除所有日期的打字统计？词频与样本会保留。") {
                    work("正在清空…") {
                        db.writableDatabase.delete("hours",null,null)
                        db.writableDatabase.delete("ranks",null,null)
                    }
                }
            }
        }
    }
}
