package cn.fuxi.input.fuxi

import android.app.AlertDialog
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import android.text.InputFilter
import android.text.TextUtils
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs

class KeyboardEditor : ComponentActivity() {
    private val prefs by lazy { FuxiPrefs(this) }
    private val modes by lazy { FuxiFiles(this).modes() }
    private val titles by lazy { modes.associate { it.key to it.label } }
    private val saved by lazy {
        val base=CustomLayout.read(prefs.string("key_layout"))
        if(InterfaceState.owner(this)==null || prefs.string("key_layout").isNotEmpty())base
        else base.copy(letters=ResourcePacks.active(this,"布局")?.pages?.get("布局") ?: base.letters,
            numbers=ResourcePacks.active(this,"数字页")?.pages?.get("数字页") ?: base.numbers)
    }
    private var draft=CustomLayout.default
    private var creating=false
    private val chooseImage=registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri==null) return@registerForActivityResult
        val slot=pos
        val target=key
        val targetTab=tab
        val targetScreen=screen
        lifecycleScope.launch {
            try {
                val id=withContext(Dispatchers.IO) {
                    val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,options) }
                    require(options.outWidth>0 && options.outHeight>0)
                    options.inJustDecodeBounds=false
                    options.inSampleSize=1
                    while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>192)
                        options.inSampleSize*=2
                    val image=contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,options) }
                        ?: error("无效图片")
                    val name=UUID.randomUUID().toString().replace("-","")
                    val dir=File(filesDir,"key_icons").apply { mkdirs() }
                    File(dir,"$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
                    image.recycle()
                    name
                }
                if(screen==targetScreen && tab==targetTab && pos==slot && key==target) update(key.copy(image=id))
                else message("选中的按键已改变，请重新选择图片")
            } catch(e:CancellationException) { throw e }
              catch(_:Exception) { message("无法读取图片，请选择其他图片") }
        }
    }
    private var screen:String?=null
    private var tab=KeyboardPage.Letters
    private var pos=Position(0,0)
    private val page get()=draft.screens[screen] ?: draft[tab]
    private val key get()=page[pos]
    private data class Snapshot(val draft:CustomLayout,val tab:KeyboardPage,val pos:Position,val screen:String?)
    private val undo=ArrayDeque<Snapshot>()
    private val ink get()=if(systemNight) 0xffe3eef2.toInt() else 0xff153037.toInt()
    private val accent get()=if(systemNight) 0xff70e1c8.toInt() else 0xff007067.toInt()
    private val pale get()=if(systemNight) 0xff25453f.toInt() else 0xffddf3ed.toInt()
    private val surface get()=if(systemNight) 0xff1b292f.toInt() else Color.WHITE
    private lateinit var preview:Preview
    private lateinit var details:LinearLayout
    private lateinit var tabs:LinearLayout
    private lateinit var scroll:ScrollView
    private fun dp(x:Int)=(resources.displayMetrics.density*x+.5f).toInt()
    private fun tile(tint:Int)=GradientDrawable().apply { setColor(tint); cornerRadius=dp(12).toFloat() }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun label(s:String,size:Int=15,color:Int=ink)=TextView(this).apply {
        text=s
        textSize=size.toFloat()
        setTextColor(color)
        gravity=Gravity.CENTER_VERTICAL
        setSingleLine()
        ellipsize=TextUtils.TruncateAt.END
    }
    private fun LinearLayout.line(block:LinearLayout.()->Unit) {
        addView(LinearLayout(this@KeyboardEditor).apply {
            gravity=Gravity.CENTER_VERTICAL
            block()
        },LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(5) })
    }
    private fun LinearLayout.cell(v:View,weight:Float=1f) {
        addView(v,LinearLayout.LayoutParams(0,dp(44),weight).apply { setMargins(dp(2),0,dp(2),0) })
    }
    private fun LinearLayout.button(name:String,active:Boolean=false,click:()->Unit) {
        cell(label(name,14,if(active) surface else accent).apply {
            background=tile(if(active) accent else pale)
            gravity=Gravity.CENTER
            typeface=Typeface.DEFAULT_BOLD
            setOnClickListener { click() }
        })
    }
    private fun message(s:String)=Toast.makeText(this,s,Toast.LENGTH_SHORT).show()

    override fun onStop() { super.onStop(); ExternalData.schedule(this) }
    override fun onCreate(savedInstanceState:Bundle?) {
        val state=savedInstanceState
        super.onCreate(state)
        panoramic=state?.getBoolean("panoramic") ?: false
        creating=state?.getBoolean("creating") ?: false
        draft=state?.getString("draft")?.let(CustomLayout::read) ?: saved
        tab=KeyboardPage.entries.getOrElse(state?.getInt("tab") ?: 0) { KeyboardPage.Letters }
        screen=state?.getString("screen")?.takeIf { it in draft.screens }
        if(state!=null) pos=Position(state.getInt("row"),state.getInt("column"))
        val root=column().apply { setBackgroundColor(if(systemNight) 0xff101c21.toInt() else 0xfff3f7f7.toInt()) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v,ins ->
            val edges=ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(edges.left+dp(10),edges.top+dp(6),edges.right+dp(10),edges.bottom)
            ins
        }
        root.line {
            button("返回") { exitEditor() }
            cell(label("自定义键盘",19).apply { typeface=Typeface.DEFAULT_BOLD; gravity=Gravity.CENTER },2.6f)
            button("保存",true) {
                fun saveLayout() {
                    if(draft.wallpaper!=saved.wallpaper)prefs.set("scene",0)
                    useLayout(prefs,draft,layoutChoices(this@KeyboardEditor,prefs))
                    if(InterfaceState.owner(this@KeyboardEditor)==null)ResourcePacks.choose(this@KeyboardEditor,"布局",null)
                    message("已保存，下次打开键盘时生效")
                    finish()
                }
                if(creating) input("新布局名称","",28) { raw ->
                    val name=raw.trim()
                    require(name.isNotEmpty() && !presets.contains(name) && name !in CustomLayout.builtIns) { "请填写未使用的名称" }
                    presets.edit().putString(name,draft.encode()).apply()
                    saveLayout()
                } else saveLayout()
            }
        }
        tabs=column()
        root.addView(tabs)
        preview=Preview()
        root.addView(preview,LinearLayout.LayoutParams(-1,dp((resources.configuration.screenHeightDp*0.32f).toInt().coerceIn(108,260))))
        details=column().apply { background=tile(surface); setPadding(dp(9),dp(8),dp(9),dp(16)) }
        scroll=ScrollView(this).apply { addView(details) }
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f).apply { topMargin=dp(8) })
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) { exitEditor() }
        render()
        if(state==null && intent.getBooleanExtra("new_layout",false)) newLayout()
    }
    private fun modify(next:CustomLayout,id:String?=screen) {
        if(next!=draft) {
            if(undo.size==50) undo.removeFirst()
            undo.addLast(Snapshot(draft,tab,pos,screen))
            draft=next
        }
        if(id!=screen) {
            screen=id
            tab=KeyboardPage.Letters
            pos=Position(0,0)
        }
        render()
        scroll.scrollTo(0,0)
    }
    private val chooseScene=registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri==null) return@registerForActivityResult
        lifecycleScope.launch {
            try {
                message("正在读取场景图层…")
                val name=withContext(Dispatchers.IO) { SceneImport.load(this@KeyboardEditor,uri) }
                modify(draft.copy(wallpaper=name))
                message("已导入可读取的图层，保存布局后生效")
            } catch(e:CancellationException) { throw e }
              catch(_:Exception) { message("未能导入，请检查场景、纹理格式或文件大小。原背景已保留") }
        }
    }
    private var panoramic=false
    private val chooseBackground=registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri==null) return@registerForActivityResult
        val pano=panoramic
        lifecycleScope.launch {
            try {
                val name=withContext(Dispatchers.IO) {
                    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,opts) }
                    require(opts.outWidth>0 && opts.outHeight>0)
                    opts.inJustDecodeBounds=false
                    opts.inSampleSize=1
                    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>(if(pano) 3000 else 1800)) opts.inSampleSize*=2
                    val bmp=contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,opts) }
                        ?: error("图片格式不支持")
                    val name=UUID.randomUUID().toString().replace("-","")
                    val dir=File(filesDir,"backgrounds").apply { mkdirs() }
                    try { File(dir,"$name.jpg").outputStream().use { check(bmp.compress(Bitmap.CompressFormat.JPEG,90,it)) } }
                    finally { bmp.recycle() }
                    name
                }
                modify(draft.copy(wallpaper=if(pano) "pano:$name" else name))
            } catch(e:CancellationException) { throw e }
              catch(_:Exception) { message("无法读取背景图") }
        }
    }

    private fun screenMenu() {
        val ids=draft.screens.keys.sorted()
        choose("自定义页面",listOf("＋ 新建页面并指定 ID")+ids) { n ->
            if(n==0) {
                input("页面 ID · 文字、数字、下划线或短横线","",24) { id ->
                    require(CustomLayout.validId(id) && id !in draft.screens) { "ID 无效或已存在" }
                    choose("新建 · $id",listOf("从快捷面板开始","复制当前页面","自由画布 · 从一个键开始")) { copy ->
                        val value=when(copy) { 0 -> CustomLayout.blankScreen(); 1 -> page; else -> emptyCanvas() }
                        modify(draft.copy(screens=draft.screens+(id to value)),id)
                        message("在工具栏或按键功能中绑定「$id」")
                    }
                }
            } else {
                val id=ids[n-1]
                choose(id,listOf("编辑页面","绑定到工具栏","删除页面")) { action ->
                    when(action) {
                        0 -> modify(draft,id)
                        1 -> toolbarMenu("page:$id")
                        else -> if(draft.links(id)) message("请先解除工具栏或其他页面对此 ID 的绑定")
                            else confirm("删除「$id」？") { modify(draft.copy(screens=draft.screens-id),null) }
                    }
                }
            }
        }
    }
    private fun toolbarMenu(target:String?=null) {
        val labels=ToolbarItems.labels+draft.screens.keys.associate { "page:$it" to "页面 · $it" }
        val items=draft.toolbar.toMutableList()
        fun showItems() {
            val rows=items.mapIndexed { i,v -> "${i+1}     "+labels[v] }+
                if(items.size<9) listOf("＋ 添加按钮") else emptyList()
            fun bind(i:Int) {
                val free=labels.keys.filterNot { it in items }
                choose("选择按钮",free.map { labels.getValue(it) }) { n ->
                    if(i==items.size) items.add(free[n]) else items[i]=free[n]
                    showItems()
                }
            }
            AlertDialog.Builder(this).setTitle("工具栏 · 点按调整位置或功能")
                .setItems(rows.toTypedArray()) { _,i ->
                    if(i==items.size) bind(i)
                    else choose(labels.getValue(items[i]),listOf("替换功能","交换位置","移除按钮")) { action ->
                        when(action) {
                            0 -> bind(i)
                            1 -> choose("交换到",rows.take(items.size)) { j ->
                                java.util.Collections.swap(items,i,j)
                                showItems()
                            }
                            else -> {
                                if(items.size==1) message("至少保留一个按钮") else items.removeAt(i)
                                showItems()
                            }
                        }
                    }
                }.setNegativeButton("取消",null)
                .setNeutralButton("恢复默认") { _,_ -> modify(draft.copy(toolbar=ToolbarItems.defaults)) }
                .setPositiveButton("应用") { _,_ -> modify(draft.copy(toolbar=items.toList())) }.show()
        }
        if(target==null || target in items) showItems()
        else if(items.size<9) { items.add(target); showItems() }
        else choose("替换工具栏中的哪个按钮？",items.map { labels.getValue(it) }) { i ->
            items[i]=target
            showItems()
        }
    }

    private fun emptyCanvas()=KeyPage(listOf(KeyRow(listOf(Key("a")))),listOf(KeyBox(4250,3900,1500,2200)))

    private fun newLayout() {
        choose("新建布局",listOf("复制当前布局","全键盘","九宫格","精简起步 · 自己加键","自由画布 · 从一个键开始")) { choice ->
            creating=true
            loadPreset(listOf(draft,CustomLayout.default,CustomLayout.nine,CustomLayout.starter(),
                CustomLayout.default.copy(letters=emptyCanvas()))[choice])
        }
    }
    override fun onSaveInstanceState(outState:Bundle) {
        outState.putBoolean("panoramic",panoramic)
        outState.putBoolean("creating",creating)
        outState.putString("draft",draft.encode())
        outState.putInt("tab",tab.ordinal)
        outState.putString("screen",screen)
        outState.putInt("row",pos.row)
        outState.putInt("column",pos.column)
        super.onSaveInstanceState(outState)
    }
    private fun confirm(title:String,action:()->Unit) {
        AlertDialog.Builder(this).setTitle(title).setNegativeButton("取消",null)
            .setPositiveButton("确定") { _,_ -> action() }.show()
    }
    private fun exitEditor() {
        fun home() {
            if(isTaskRoot) startActivity(android.content.Intent(this,cn.fuxi.ControlCenter::class.java)
                .putExtra("page",-1).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        }
        if(saved==draft) home() else confirm("放弃未保存的修改？") { home() }
    }
    private fun applyPage(value:KeyPage,selected:Position=pos) {
        if(value!=page) {
            if(undo.size==50) undo.removeFirst()
            undo.addLast(Snapshot(draft,tab,pos,screen))
            draft=screen?.let { draft.copy(screens=draft.screens+(it to value)) } ?: draft.replace(tab,value)
        }
        pos=selected
        render()
    }
    private fun update(k:Key)=applyPage(page.replace(pos,k))
    private fun add(newRow:Boolean,component:Boolean=false) {
        val r=pos.row
        val row=page.rows[r]
        if(newRow && page.rows.size==7) return message("最多 7 行")
        if(page.boxes==null && !newRow && row.keys.size==14) return message("每行最多 14 个键")
        fun insert(added:Key) {
            if(page.boxes!=null) applyPage(page.insertFree(added),Position(0,row.keys.size))
            else if(newRow) applyPage(KeyPage(page.rows.toMutableList().apply { add(r+1,KeyRow(listOf(added))) }),Position(r+1,0))
            else applyPage(page.change(r,row.copy(keys=row.keys.toMutableList().apply { add(pos.column+1,added) })),
                Position(r,pos.column+1))
            scroll.scrollTo(0,0)
        }
        if(component) {
            val items=Bindings.components.entries.toList()
            choose("插入组件",items.map { it.value }) { insert(Bindings.component(items[it].key)) }
        } else chooseAction(0) { action ->
            insert(if(action.startsWith("letters:")) FuxiLayout.group(action.drop(8)) else Key(action).withTap(action))
        }
    }
    private fun removeKey() {
        val count=page.boxes?.size
        if(count!=null) {
            if(count==1) return message("至少保留一个按键")
            applyPage(page.layer(pos.column,null),Position(0,minOf(count-2,pos.column)))
            return
        }
        val rows=page.rows.toMutableList()
        val row=rows[pos.row]
        if(row.keys.size==1) {
            if(rows.size==1) return message("至少保留一个按键")
            rows.removeAt(pos.row)
        } else rows[pos.row]=row.copy(keys=row.keys.toMutableList().apply { removeAt(pos.column) })
        val r=minOf(pos.row,rows.lastIndex)
        applyPage(KeyPage(rows),Position(r,minOf(pos.column,rows[r].keys.lastIndex)))
    }

    private val presets by lazy { getSharedPreferences("keyboard_presets",MODE_PRIVATE) }

    private fun loadPreset(layout:CustomLayout) {
        if(layout!=draft) {
            if(undo.size==50) undo.removeFirst()
            undo.addLast(Snapshot(draft,tab,pos,screen))
            draft=layout
        }
        screen=null
        pos=Position(0,0)
        render()
        scroll.scrollTo(0,0)
        message("已载入预览，点击保存后使用")
    }

    private fun presetMenu() {
        val names=presets.all.keys.sorted()
        val labels=listOf("＋  将所有页面另存为预设","全键盘 · 九宫格数字","九宫格字母 · ABC、DEF","经典布局 · 横排数字")+names.map { "我的预设  ·  $it" }
        choose("键盘预设",labels) { i ->
            when(i) {
                0 -> input("保存字母、数字与编辑页","",28) {
                    val name=it.trim()
                    require(name.isNotEmpty()) { "请输入预设名称" }
                    fun saveCopy() {
                        presets.edit().putString(name,draft.encode()).apply()
                        message("已保存预设「$name」")
                    }
                    if(presets.contains(name)) confirm("覆盖预设「$name」？") { saveCopy() } else saveCopy()
                }
                1 -> loadPreset(CustomLayout.default)
                2 -> loadPreset(CustomLayout.nine)
                3 -> loadPreset(CustomLayout.classic)
                else -> {
                    val name=names[i-4]
                    val value=presets.getString(name,null) ?: return@choose
                    choose(name,listOf("载入并编辑","用当前布局覆盖","重命名","删除预设")) { action ->
                        when(action) {
                            0 -> loadPreset(CustomLayout.read(value))
                            1 -> confirm("用当前布局覆盖「$name」？") {
                                presets.edit().putString(name,draft.encode()).apply()
                                message("已更新预设")
                            }
                            2 -> input("重命名预设",name,28) { raw ->
                                val newName=raw.trim()
                                require(newName.isNotEmpty()) { "请输入预设名称" }
                                require(name==newName || !presets.contains(newName)) { "名称已存在" }
                                presets.edit().remove(name).putString(newName,value).apply()
                            }
                            3 -> confirm("删除「$name」？不会改变正在使用的键盘。") {
                                presets.edit().remove(name).apply()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun render() {
        preview.refreshBackground()
        preview.invalidate()
        tabs.removeAllViews()
        tabs.line {
            for(n in KeyboardPage.entries) button(n.title,screen==null && tab==n) {
                if(screen!=null || tab!=n) { screen=null; tab=n; pos=Position(0,0); render(); scroll.scrollTo(0,0) }
            }
            button("新建") { newLayout() }
            button("预设") { presetMenu() }
            button("撤销") {
                val last=undo.removeLastOrNull() ?: return@button message("还没有修改")
                draft=last.draft
                screen=last.screen
                tab=last.tab
                pos=last.pos
                render()
            }
        }
        details.removeAllViews()
        val row=page.rows[pos.row]
        val boxes=page.boxes
        val free=boxes!=null
        with(details) {
            line {
                button("行列布局",!free) {
                    if(free) confirm("将按位置重新排列成行，独立键高及层级将重置，可撤销。") {
                        try { applyPage(page.grid(),Position(0,0)) }
                        catch(e:IllegalArgumentException) { message(e.message ?: "无法转为行列布局") }
                    }
                }
                button("自由布局",free) {
                    if(!free) applyPage(page.free(),Position(0,page.rows.take(pos.row).sumOf { it.keys.size }+pos.column))
                }
                if(free) button(if(prefs.flag("snap_free")) "吸附 ✓" else "吸附关",prefs.flag("snap_free")) {
                    prefs.set("snap_free",!prefs.flag("snap_free"))
                    render()
                }
            }
            line {
                button(screen ?: "＋ 页面",screen!=null) { screenMenu() }
                button("工具栏") { toolbarMenu() }
                button("背景图") {
                    choose("键盘背景",listOf("跟随主题渐变","静态图片","全景图片 · 陀螺仪","Wallpaper Engine · 导入场景","超立方体")) {
                        when(it) {
                            0 -> modify(draft.copy(wallpaper=""))
                            1,2 -> { panoramic=it==2; chooseBackground.launch("image/*") }
                            3 -> AlertDialog.Builder(this@KeyboardEditor).setTitle("导入场景图层")
                                .setMessage("选择 ZIP 或 scene.pkg（最多 128 MB）。读取最多八层图片并添加触摸视差，忽略脚本、着色器和不支持的纹理。建议在主题配色里降低键帽不透明度。")
                                .setPositiveButton("选择文件") { _,_ -> chooseScene.launch("*/*") }
                                .setNegativeButton("取消",null).show()
                            4 -> choose("几何背景 · 选择形状",SolidMesh.choices.values.toList()){
                                modify(draft.copy(wallpaper=SolidMesh.choices.keys.elementAt(it)))
                            }
                        }
                    }
                }
            }
            if(boxes!=null) {
                val box=boxes[pos.column]
                fun align() {
                    choose("对齐到画布",listOf("水平居中","垂直居中","正中","靠左","靠右","靠上","靠下")) { n ->
                        val x=when(n) { 0,2 -> (PLANE-box.w)/2; 3 -> 0; 4 -> PLANE-box.w; else -> box.x }
                        val y=when(n) { 1,2 -> (PLANE-box.h)/2; 5 -> 0; 6 -> PLANE-box.h; else -> box.y }
                        applyPage(page.box(pos.column,box.move(x,y)))
                    }
                }
                line {
                    cell(label(key.caption.ifEmpty { Bindings.name(key.main,titles) }+"   ·   第 ${pos.column+1} 层",14,accent),1.2f)
                    cell(label("拖动移位，拉右下角缩放",13).apply { gravity=Gravity.END or Gravity.CENTER_VERTICAL },1.8f)
                }
                line {
                    button("＋ 组件") { add(false,true) }
                    button("＋ 按键") { add(false) }
                    button("复制") { applyPage(page.insertFree(key,box),Position(0,boxes.size)) }
                    button("删除") { removeKey() }
                }
                line {
                    button("图层  ${boxes.size}") {
                        val keys=page.rows.single().keys
                        choose("选择图层 · 上层优先",keys.indices.reversed().map { i ->
                            "${i+1}    "+keys[i].caption.ifEmpty { Bindings.name(keys[i].main,titles) }
                        }) { index -> applyPage(page,Position(0,keys.lastIndex-index)) }
                    }
                    fun layer(n:Int)=applyPage(page.layer(pos.column,n),Position(0,n))
                    button("对齐") { align() }
                    button("移到最上") { layer(boxes.lastIndex) }
                    button("移到最下") { layer(0) }
                }
                fun adjust(title:String,value:Int,min:Int,end:Int,make:(Int)->KeyBox) {
                    val name=label("",13,accent)
                    fun caption(n:Int) { name.text="$title  "+("%.1f%%".format(n/100f)) }
                    caption(value)
                    name.setOnClickListener {
                        input("$title · 百分比", (value/100.0).toString(),8) { raw ->
                            val n=raw.trim().removeSuffix("%").replace(',','.').toDoubleOrNull()
                            require(n!=null && n.isFinite() && n in min/100.0..end/100.0) {
                                "范围为 ${min/100.0}% 至 ${end/100.0}%"
                            }
                            applyPage(page.box(pos.column,make(Math.round(n*100).toInt())))
                        }
                    }
                    line {
                        cell(name)
                        cell(SeekBar(this@KeyboardEditor).apply {
                            max=end-min
                            progress=value-min
                            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                                override fun onStartTrackingTouch(bar:SeekBar) {}
                                override fun onProgressChanged(bar:SeekBar,n:Int,user:Boolean) {
                                    if(!user) return
                                    caption(n+min)
                                    preview.sizing=page.box(pos.column,make(n+min))
                                    preview.invalidate()
                                }
                                override fun onStopTrackingTouch(bar:SeekBar) {
                                    preview.sizing=null
                                    applyPage(page.box(pos.column,make(bar.progress+min)))
                                }
                            })
                        },2.2f)
                    }
                }
                addView(label("点数值精确输入百分比，或拖动滑杆调整",12,accent))
                adjust("横坐标",box.x,0,PLANE-box.w) { box.move(it,box.y) }
                adjust("纵坐标",box.y,0,PLANE-box.h) { box.move(box.x,it) }
                adjust("键宽",box.w,minOf(220,box.w),PLANE-box.x) { box.resize(it,box.h) }
                adjust("键高",box.h,minOf(300,box.h),PLANE-box.y) { box.resize(box.w,it) }
            } else {
            line {
                cell(label(key.caption.ifEmpty { Bindings.name(key.main,titles) }+"   ·   ${pos.row+1} 行 ${pos.column+1} 列",14,accent).apply { typeface=Typeface.DEFAULT_BOLD },1.4f)
                cell(label("点选按键，拖动自动对齐",13).apply { gravity=Gravity.END or Gravity.CENTER_VERTICAL },1.5f)
            }
            line {
                button("＋ 组件") { add(false,true) }
                button("＋ 按键") { add(false) }
                button("＋ 新行") { add(true) }
                button("删除键") { removeKey() }
            }
            line {
                button("复制键") {
                    if(row.keys.size>=14) return@button message("每行最多 14 个键")
                    val next=pos.copy(column=pos.column+1)
                    val copy=key
                    applyPage(page.change(pos.row,row.copy(keys=row.keys.toMutableList().apply {
                        add(next.column,copy)
                    })),next)
                }
                fun moveRow(delta:Int) {
                    val dest=pos.row+delta
                    if(dest !in page.rows.indices) return
                    val reordered=page.rows.toMutableList()
                    reordered.add(dest,reordered.removeAt(pos.row))
                    applyPage(KeyPage(reordered),pos.copy(row=dest))
                }
                button("整行上移") { moveRow(-1) }
                button("整行下移") { moveRow(1) }
            }
            fun sizeSlider(title:String,value:Float,min:Float,limit:Float,change:(Float)->KeyPage) {
                val caption=label("$title   $value",13,accent)
                line {
                    cell(caption)
                    cell(SeekBar(this@KeyboardEditor).apply {
                        max=((limit-min)*4).toInt()
                        progress=((value-min)*4).toInt()
                        setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                            override fun onStartTrackingTouch(bar:SeekBar) {}
                            override fun onProgressChanged(bar:SeekBar,n:Int,user:Boolean) {
                                if(!user) return
                                val v=min+n/4f
                                caption.text="$title   $v"
                                preview.sizing=change(v)
                                preview.invalidate()
                            }
                            override fun onStopTrackingTouch(bar:SeekBar) {
                                preview.sizing=null
                                applyPage(change(min+bar.progress/4f))
                            }
                        })
                    },2.2f)
                }
            }
            sizeSlider("键宽",key.width,.5f,8f) { page.replace(pos,key.copy(width=it)) }
            sizeSlider("行高",row.weight,.5f,3f) { page.change(pos.row,row.copy(weight=it)) }
            }
            if(key.main !in listOf("Spacer","Stick","Trackpad")) line {
                button(if(key.image.isEmpty()) "选择图片图标" else "更换图片图标") { chooseImage.launch("image/*") }
                if(key.image.isNotEmpty()) button("移除图标") { update(key.copy(image="")) }
            }
            fun option(title:String,value:String,click:()->Unit) {
                line {
                    background=tile(surface)
                    setPadding(dp(12),0,dp(10),0)
                    cell(label(title))
                    cell(label(value,14,accent).apply { gravity=Gravity.END or Gravity.CENTER_VERTICAL },2.4f)
                    addView(label("  ›",19,accent))
                    setOnClickListener { click() }
                }
            }
            if(key.main in listOf("Stick","Trackpad","Spacer")) {
                val description=when(key.main) {
                    "Stick" -> "拖动摇杆移动光标，按住会连续移动。"
                    "Trackpad" -> "在触控板上滑动，按距离移动光标。"
                    else -> "留白只占布局空间，不响应按键。"
                }
                line { cell(label(description,13,accent)) }
                return@with
            }
            if(ThemeParts.wheel(this@KeyboardEditor) && !key.cursor && key.main!=" ") option("按键轮盘",if(key.wheel.isEmpty()) "自定义方向和选项" else "已配置 ${key.wheel.size} 项") {
                editWheel()
            }
            option("键帽文字",key.caption.ifEmpty { "自动" }) {
                input("键帽文字 · 留空自动显示",key.caption,16) { update(key.copy(caption=it)) }
            }
            fun legend(title:String,current:String?,set:(String?)->Unit) {
                option(title,current?.ifEmpty { "隐藏" } ?: "跟随滑动功能") {
                    choose(title,listOf("跟随滑动功能","自定义文字","隐藏")) { mode ->
                        when(mode) {
                            0 -> set(null)
                            1 -> input("$title · 仅改变显示",current.orEmpty(),12) { set(it.trim()) }
                            2 -> set("")
                        }
                    }
                }
            }
            legend("键帽上标",key.upperCaption) { update(key.copy(upperCaption=it)) }
            legend("键帽下标",key.lowerCaption) { update(key.copy(lowerCaption=it)) }
            listOf(key.main,key.upperAction,key.lowerAction,key.hold).forEachIndexed { index,action ->
                val title=listOf("轻点","上滑","下滑","长按")[index]
                val value=when {
                    index==3 && key.holdAction=="disabled" -> "未绑定"
                    index==3 && key.holdAction=="Voice" -> "语音输入"
                    index==3 && key.holdAction=="language" -> "切换中英"
                    index==3 && key.wheel.isNotEmpty() && key.hold.isEmpty() -> "自定义轮盘"
                    index==3 && key.more.isNotEmpty() -> (if(key.main.startsWith("letters:")) "选字母  " else "符号组  ")+key.more
                    index==3 && key.main=="⌫" && action.isEmpty() -> "连续退格"
                    index in 1..2 && key.cursor -> "四向移动光标"
                    action.startsWith("mode:") -> "切换至 "+Bindings.name(action,titles)
                    action.startsWith("code:") -> "编码  "+action.drop(5)
                    action.startsWith("text:") -> "文字  "+action.drop(5)
                    else -> Bindings.name(action,titles).ifEmpty { "未绑定" }
                }
                option(title,value) {
                    if(key.wheel.isNotEmpty() && index in 1..2) {
                        editWheel()
                        return@option
                    }
                    chooseAction(index) { a ->
                        val base=when {
                            key.cursor && index in 1..2 -> key.copy(up="",down="")
                            index==0 && (key.caption==Bindings.name(key.main,titles) || key.main=="ABC" && key.caption=="返回") ->
                                key.copy(caption=if(tab==KeyboardPage.Edit) Bindings.name(a,titles) else "")
                            else -> key
                        }
                        update(when {
                            a=="cursor" -> base.copy(up="↑",down="↓")
                            index==0 && a==" " -> base.withTap(a).copy(wheel=emptyList(),more="")
                            index==0 && a.startsWith("letters:") -> base.withTap(a).copy(hold="",more=a.drop(8))
                            index==0 && key.main.startsWith("letters:") -> base.withTap(a).copy(more="")
                            index==0 -> base.withTap(a)
                            index==1 -> base.copy(up=a)
                            index==2 -> base.copy(down=a)
                            a.startsWith("group:") -> base.copy(hold="",more=a.drop(6),wheel=emptyList())
                            else -> base.copy(hold=if(a.isEmpty() && key.main==" ") "disabled" else a,more="")
                        })
                    }
                }
            }
            fun stepper(title:String,current:Float,lo:Float,hi:Float,change:(Float)->Unit) {
                line {
                    cell(label("$title  $current"),2.6f)
                    button("−") { change((current-.25f).coerceAtLeast(lo)) }
                    button("＋") { change((current+.25f).coerceAtMost(hi)) }
                }
            }
            if(!free) stepper("键前留白",key.before,0f,4f) { update(key.copy(before=it)) }
            if(!free) stepper("整行两侧留白",row.inset,0f,3f) { applyPage(page.change(pos.row,row.copy(inset=it))) }
            line {
                button("恢复本页默认布局") {
                    confirm("恢复本页默认布局？") {
                        val defaults=CustomLayout.default
                        applyPage(if(screen==null) defaults[tab] else CustomLayout.blankScreen(),Position(0,0))
                    }
                }
            }
        }
    }

    private fun editWheel() {
        val actions=key.wheel.ifEmpty {
            val defaults=keyWheel(key,key.up,key.down,false).map {
                if(it.tones.isNotEmpty()) "tones:"+it.tones else it.action ?: "text:"+it.label
            }.distinct().toMutableList()
            if(defaults.size<4) {
                val fill=listOf(key.up,"text:。",key.down,"text:，","text:！","text:？").filter { it.isNotEmpty() }
                for(action in fill) if(action !in defaults) defaults.add(action)
            }
            defaults.take(16)
        }.toMutableList()
        fun name(action:String)=when {
            action.startsWith("tones:") -> "声调  "+action.drop(6)
            action.startsWith("sub:") -> "二级  "+action.drop(4)
            else -> Bindings.name(action,titles)
        }
        fun slot(i:Int)=listOf("↑  上滑","→  右滑","↓  下滑","←  左滑").getOrNull(i) ?: "环上第 ${i+1} 项"
        fun menu() {
            fun assign(index:Int,a:String) {
                val next=actions.toMutableList()
                if(index==actions.size) next.add(a) else next[index]=a
                if(!validWheel(next)) {
                    message("请勿重复，二级菜单限一个且放在四向之外")
                } else {
                    actions.clear()
                    actions.addAll(next)
                }
                menu()
            }
            fun bind(index:Int) {
                val opts=mutableListOf("输入文字或符号","绑定内置功能或方案")
                if(index>=4) opts.add("二级半圆 · 四个字符")
                choose(slot(index),opts) { n ->
                    when(n) {
                        0 -> input("原样输入的文字或符号","",32) {
                            require(it.isNotBlank()) { "请输入文字或符号" }
                            assign(index,"text:$it")
                        }
                        1 -> chooseAction(0) { assign(index,it) }
                        2 -> input("按顺时针输入四个不同字符","",8) {
                            require(it.length==4 && it.toSet().size==4 && it.none { c -> c.isSurrogate() || c.isWhitespace() }) { "请输入四个不同的单字符" }
                            assign(index,"sub:$it")
                        }
                    }
                }
            }
            val rows=actions.mapIndexed { i,a -> slot(i)+"    "+name(a) }+if(actions.size<16) listOf("＋ 添加选项") else emptyList()
            AlertDialog.Builder(this).setTitle("轮盘 · 点按修改或交换位置")
                .setItems(rows.toTypedArray()) { _,i ->
                    if(i==actions.size) bind(i)
                    else choose(slot(i),listOf("更换功能","交换位置")+(if(i>=4) listOf("移除") else emptyList())) { n ->
                        when(n) {
                            0 -> bind(i)
                            1 -> choose("交换到",rows.take(actions.size)) { j ->
                                val next=actions.toMutableList()
                                java.util.Collections.swap(next,i,j)
                                if(!validWheel(next)) message("二级菜单需放在四向之外")
                                else java.util.Collections.swap(actions,i,j)
                                menu()
                            }
                            2 -> { actions.removeAt(i); menu() }
                        }
                    }
                }
                .setNeutralButton("恢复自动") { _,_ -> update(key.copy(wheel=emptyList())) }
                .setNegativeButton("取消",null)
                .setPositiveButton("应用") { _,_ ->
                    if(validWheel(actions)) {
                        update(key.copy(wheel=actions.toList()))
                        if(!prefs.flag("symbol_wheel")) message("请在当前主题中启用按键轮盘")
                    } else message("请检查轮盘选项")
                }.show()
        }
        menu()
    }

    private fun choose(title:String,items:List<String>,action:(Int)->Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _,i -> action(i) }
            .setNegativeButton("取消",null).show()
    }
    private fun input(title:String,initial:String,limit:Int,accept:(String)->Unit) {
        val field=EditText(this).apply {
            setSingleLine()
            filters=arrayOf(InputFilter.LengthFilter(limit))
            setText(initial)
            setSelection(text.length)
        }
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(field)
            .setNegativeButton("取消",null).setPositiveButton("确定",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                accept(field.text.toString())
                dialog.dismiss()
            } catch(e:IllegalArgumentException) { field.error=e.message }
        }
    }
    private fun chooseAction(index:Int,accept:(String)->Unit) {
        val choices=buildList {
            add("字母键")
            add("多字母键")
            addAll(Bindings.categories.keys)
            add("打开自定义页面")
            add("切换 Rime 方案")
            add("输入 Rime 编码")
            add("Rime 按键与组合键")
            add("直接输入文字")
            if(index==3) add("长按符号组")
            if(index in 1..2 && key.main==" ") add("四向移动光标")
            if(index!=0) add("清除绑定")
        }
        val old=listOf(key.main,key.upperAction,key.lowerAction,key.hold)[index]
        choose("选择按键功能",choices) { i ->
            when(val category=choices[i]) {
                "字母键" -> choose(category,('a'..'z').map { it.toString() }) { accept(('a'+it).toString()) }
                "多字母键" -> input("同一按键可匹配的字母",old.substringAfter("letters:",""),26) {
                    val group=it.lowercase().toList().distinct().joinToString("")
                    require(group.length in 2..8 && group.all { c -> c in 'a'..'z' }) { "请输入 2 至 8 个不同的英文字母" }
                    accept("letters:"+group)
                }
                "打开自定义页面" -> {
                    val ids=draft.screens.keys.sorted()
                    if(ids.isEmpty()) message("请先点「＋ 页面」新建页面")
                    else choose("按页面 ID 打开",ids) { accept("page:"+ids[it]) }
                }
                "切换 Rime 方案" -> choose("切换并仅启用所选方案",modes.map { it.label }) { accept("mode:"+modes[it].key) }
                "Rime 按键与组合键" -> choose("纯血 Rime · 修饰键",modifierNames.values.toList()) { m ->
                    val mask=modifierNames.keys.toList()[m]
                    val keys=rimeKeys.keys.toList()+listOf(" ")+('!'..'~').map { it.toString() }
                    choose("发送给 Rime",keys.map { if(it==" ") "空格" else it }) { n -> accept("rime:$mask:"+keys[n]) }
                }
                "输入 Rime 编码" -> input("追加到当前编码",old.substringAfter("code:",""),48) {
                    require(it.isNotEmpty() && it.all { c -> c in '!'..'~' }) { "请输入半角字母、数字或符号" }
                    accept("code:$it")
                }
                "直接输入文字" -> input("上屏文字",old.substringAfter("text:",""),128) {
                    require(it.isNotEmpty()) { "请输入文字" }
                    accept("text:$it")
                }
                "长按符号组" -> input("每个字符一个选项，最多 8 个",key.more,16) {
                    require(it.isNotBlank() && it.codePointCount(0,it.length)<=8) { "请输入 1 到 8 个符号" }
                    accept("group:$it")
                }
                "四向移动光标" -> accept("cursor")
                "清除绑定" -> accept("")
                else -> {
                    val items=Bindings.categories.getValue(category).entries.toList()
                    choose(category,items.map { it.value }) { accept(items[it].key) }
                }
            }
        }
    }

    private inner class Preview : View(this@KeyboardEditor) {
        private val painter=KeyPainter(context)
        private val border=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=0xff72ffde.toInt()
            style=Paint.Style.STROKE
            strokeWidth=dp(2).toFloat()
        }
        private val caption=prefs.chosen(modes).caption()
        private fun face(binding:String):String {
            val face=Bindings.face(binding,titles)
            return if(binding.length==1) prefs.typingMode.key(face,tab==KeyboardPage.Numbers) else face
        }
        var sizing:KeyPage?=null
        private var from:Position?=null
        private var target:Position?=null
        private var resize=false
        private var moving:KeyPage?=null
        private var x0=0f
        private var y0=0f
        private val slop=ViewConfiguration.get(context).scaledTouchSlop
        private var lastImage:String?=null
        init {
            refreshBackground()
            contentDescription="键盘预览，点按选键，拖动换位"
        }
        fun refreshBackground() {
            if(lastImage==draft.wallpaper) return
            lastImage=draft.wallpaper
            (background as? LiveWallpaper)?.stop()
            background=LiveWallpaper.create(this,painter.skin,draft.wallpaper)
                ?: draft.picture(filesDir)?.let(painter.skin::wallpaper)
                ?: painter.skin.backdrop().apply { cornerRadius=dp(14).toFloat() }
        }
        private fun candidate():Pair<KeyPage,Position> {
            val start=from ?: return (sizing ?: page) to pos
            if(page.boxes!=null) return (moving ?: page) to start
            return page.move(start,target ?: start)
        }
        override fun onDraw(canvas:Canvas) {
            val (shown,selected)=candidate()
            if(shown.boxes!=null) {
                val grid=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=painter.skin.alpha(painter.skin.ink,78) }
                for(i in 1..19) for(j in 1..9) canvas.drawCircle(i*width/20f,j*height/10f,dp(1).toFloat(),grid)
            }
            val cells=shown.slots(width,height)
            for(cell in cells) {
                val k=shown[cell.pos]
                val w=cell.right-cell.left
                val h=cell.bottom-cell.top
                val highlight=cell.pos==selected
                val text=k.caption.ifEmpty { if(k.main==" ") caption else face(k.main) }
                canvas.save()
                canvas.translate(cell.left.toFloat(),cell.top.toFloat())
                canvas.clipRect(0,0,w,h)
                painter.drawKey(canvas,k,text,face(k.upperAction),face(k.lowerAction),w,h,highlight,digitMenu=tab==KeyboardPage.Numbers && k.main.singleOrNull()?.isDigit()==true)
                if(highlight) {
                    val pad=dp(2).toFloat()
                    canvas.drawRoundRect(pad,pad,w-pad,h-pad,4*pad,4*pad,border)
                }
                canvas.restore()
            }
            if(shown.boxes!=null) {
                val cell=cells[selected.column]
                if(moving!=null || sizing!=null) {
                    val guide=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color=painter.skin.alpha(painter.skin.accent,192)
                        strokeWidth=dp(1).toFloat()
                        pathEffect=DashPathEffect(floatArrayOf(dp(5).toFloat(),dp(3).toFloat()),0f)
                    }
                    for(x in listOf(cell.left,cell.right)) canvas.drawLine(x.toFloat(),0f,x.toFloat(),height.toFloat(),guide)
                    for(y in listOf(cell.top,cell.bottom)) canvas.drawLine(0f,y.toFloat(),width.toFloat(),y.toFloat(),guide)
                }
                border.color=painter.skin.accent
                border.style=Paint.Style.STROKE
                canvas.drawRoundRect(cell.left+1f,cell.top+1f,cell.right-1f,cell.bottom-1f,dp(7).toFloat(),dp(7).toFloat(),border)
                border.style=Paint.Style.FILL
                canvas.drawCircle(cell.right-dp(5).toFloat(),cell.bottom-dp(5).toFloat(),dp(6).toFloat(),border)
                border.style=Paint.Style.STROKE
            }
        }
        override fun onTouchEvent(event:MotionEvent):Boolean {
            (background as? LiveWallpaper)?.touch(event)
            val x=event.x
            val y=event.y
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val cells=page.slots(width,height)
                    resize=page.boxes!=null && cells[pos.column].let {
                        abs(x-it.right+dp(5))<=dp(9) && abs(y-it.bottom+dp(5))<=dp(9)
                    }
                    from=if(resize) pos else cells.lastOrNull { x>=it.left && x<it.right && y>=it.top && y<it.bottom }?.pos
                        ?: return false
                    parent.requestDisallowInterceptTouchEvent(true)
                    x0=x
                    y0=y
                    target=null
                }
                MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP -> {
                    val start=from ?: return false
                    if(page.boxes!=null) {
                        if(moving!=null || abs(x-x0)>slop || abs(y-y0)>slop) {
                            val tolerance=if(prefs.flag("snap_free")) dp(3) else 0
                            moving=page.dragBox(start.column,((x-x0)*PLANE/width).toInt(),((y-y0)*PLANE/height).toInt(),
                                resize,tolerance*PLANE/width,tolerance*PLANE/height)
                        }
                    } else if(target!=null || abs(x-x0)>slop || abs(y-y0)>slop) {
                        val next=page.snap(start,x,y,width,height)
                        if(next!=target && prefs.flag("haptics")) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        target=next
                    }
                    if(event.actionMasked==MotionEvent.ACTION_UP) {
                        val (moved,selected)=candidate()
                        clearDrag()
                        applyPage(moved,selected)
                        scroll.scrollTo(0,0)
                    }
                }
                MotionEvent.ACTION_CANCEL -> clearDrag()
            }
            invalidate()
            return true
        }
        private fun clearDrag() {
            parent.requestDisallowInterceptTouchEvent(false)
            from=null
            moving=null
            target=null
        }
    }
}
