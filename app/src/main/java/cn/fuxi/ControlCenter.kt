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
    private val titles=listOf("主题外观","字体与布局","输入方案","词频与学习","打字统计","数据导出","模型推理","英文设置")
    private val notes=listOf("八套配色 · 自定义背景","编码、整句与候选","混输 · Rime 导入与导出","自造词与个人偏好","速度、码长与常用词","样本与上屏记录","小模型与内存管理","候选大小写")
    private val ink=Color.rgb(21,48,55)
    private val muted=Color.rgb(80,106,111)
    private val accent=Color.rgb(0,112,103)
    private val pale=Color.rgb(222,242,237)
    private val danger=Color.rgb(166,56,43)
    private var page=-1
    private var demo=0
    private var action=""
    private var generation=0
    private var busy=false
    private lateinit var scroll:ScrollView
    private lateinit var body:LinearLayout
    private var search=""
    private var custom=false
    private val timeline=Timeline()
    private val picker=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if(result.resultCode==RESULT_OK) result.data?.let { data ->
            val list=data.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri } } ?: listOfNotNull(data.data)
            if(list.isNotEmpty()) process(action,list)
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        val state=savedInstanceState
        super.onCreate(state)
        page=state?.getInt("page") ?: intent.getIntExtra("page",-1).coerceIn(-1,7)
        action=state?.getString("action") ?: ""
        scroll=ScrollView(this).apply { isFillViewport=true; isVerticalScrollBarEnabled=false }
        body=column()
        scroll.addView(body,FrameLayout.LayoutParams(-1,-2))
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, ins ->
            val edge=ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(edge.left,edge.top,edge.right,edge.bottom)
            ins
        }
        onBackPressedDispatcher.addCallback(this) { if(page==-1) finish() else go(-1) }
        show()
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        go(intent.getIntExtra("page",-1).coerceIn(-1,7))
    }
    override fun onSaveInstanceState(outState:Bundle) {
        val state=outState
        state.putInt("page",page)
        state.putString("action",action)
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
    private fun card(title:String="",color:Int=Color.WHITE,block:LinearLayout.()->Unit) {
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
        label(value,14,if(selected) Color.WHITE else if(red) danger else accent,true).apply {
            gravity=Gravity.CENTER
            background=tile(if(selected) accent else if(red) 0xffffebe5.toInt() else pale,12)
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
            minimumHeight=dp(60)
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
    private fun work(title:String,task:suspend ()->Unit) {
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
                toast("已完成")
            } catch(e:CancellationException) { throw e }
              catch(e:Exception) { toast("操作失败 · "+(e.message ?: "请检查文件格式")) }
            finally { busy=false; dialog.dismiss(); show() }
        }
    }
    private fun query(target:LinearLayout,task:()->List<List<String>>,render:LinearLayout.(List<List<String>>)->Unit) {
        val token=generation
        lifecycleScope.launch {
            val result=withContext(db.io) { task() }
            if(generation==token) target.render(result)
        }
    }
    private fun go(next:Int) { page=next; show(true) }
    private fun show(top:Boolean=false) {
        generation++
        val y=if(top) 0 else scroll.scrollY
        body.removeAllViews()
        val margin=maxOf(dp(16),(resources.displayMetrics.widthPixels-dp(680))/2)
        body.setPadding(margin,dp(14),margin,dp(32))
        if(page>=0) body.line(0) {
            put(chip(" ‹ 返回 ") { go(-1) })
            put(label(titles[page],22,ink,true),14,1f)
            put(label("自动保存",12,muted))
        }
        when(page) {
            0,1 -> appearance()
            2 -> schemes()
            3 -> learning()
            4 -> statistics()
            5 -> samples()
            6 -> models()
            7 -> english()
            else -> home()
        }
        scroll.post { scroll.scrollTo(0,y) }
    }
    private fun home() {
        card(color=ink) {
            line(0) {
                addView(ImageView(this@ControlCenter).apply { setImageResource(R.drawable.fuxi_mark) },
                    LinearLayout.LayoutParams(dp(58),dp(58)))
                put(column().apply {
                    put(label("伏羲鹅",26,Color.WHITE,true))
                    put(label("RIME    /    "+(files.modes().find { it.key==p.active }?.label ?: "全拼五笔"),13,0xff91e0ce.toInt()),3)
                },14,1f)
            }
            line(18) {
                button("启用输入法") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                button("切换到伏羲鹅",true) { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            }
        }
        card {
            put(EditText(this@ControlCenter).apply { hint="在这里试打 · nihao 或 wqvb"; textSize=16f; setSingleLine() })
            note("上滑或下滑输入键帽上的符号，长按选同类标点。按住空格向四个方向滑动可移动光标。")
        }
        for((section,ids) in listOf("键盘与输入" to listOf(0,1,2,7),"本机数据" to listOf(3,4,5,6))) {
            card {
                put(label(section,13,accent,true))
                ids.forEach { i -> item(titles[i],notes[i]) { go(i) } }
            }
        }
        body.put(label("伏羲鹅   0.2.0   ·   cn.fuxi   ·   离线运行",12,muted).apply { gravity=Gravity.CENTER },20)
    }

    private fun pick(kind:String,title:String?=null) {
        action=kind
        picker.launch(Intent(if(title==null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type=when {
                kind=="wallpaper" -> "image/*"
                title==null -> "*/*"
                title.endsWith(".zip") -> "application/zip"
                title.endsWith(".tsv") -> "text/tab-separated-values"
                else -> "application/octet-stream"
            }
            if(kind=="import") putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            if(title!=null) putExtra(Intent.EXTRA_TITLE,title)
        })
    }
    private fun process(kind:String,list:List<Uri>)=work(when(kind) {
        "import" -> "正在部署 Rime 方案…"
        "model" -> "正在验证模型…"
        "wallpaper" -> "正在处理背景…"
        else -> "正在导出…"
    }) {
        val uri=list.first()
        when(kind) {
            "import" -> p.active=files.install(list)
            "model" -> {
                val bytes=contentResolver.openInputStream(uri)!!.use { Checkpoint.convert(it) }
                Student(bytes)
                files.models.mkdirs()
                val name=files.name(uri).substringBeforeLast('.').filter { it.isLetterOrDigit() || it in "_-" }.take(32)
                val file=File(files.models,name+"-"+UUID.randomUUID().toString().take(6)+".bin")
                file.writeBytes(bytes)
                p.set("model",file.name)
                p.set("model_enabled",true)
            }
            "wallpaper" -> {
                val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,opts) }
                opts.inJustDecodeBounds=false
                while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize.coerceAtLeast(1)>1800)
                    opts.inSampleSize=opts.inSampleSize.coerceAtLeast(1)*2
                val bmp=contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,opts) } ?: error("图片格式不支持")
                File(filesDir,"wallpaper.jpg").outputStream().use { check(bmp.compress(Bitmap.CompressFormat.JPEG,90,it)) }
                bmp.recycle()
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
            minimumHeight=dp(38)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar:SeekBar) {}
                override fun onProgressChanged(bar:SeekBar,n:Int,fromUser:Boolean) {
                    showValue.text="$title    ${start+n}"
                }
                override fun onStopTrackingTouch(bar:SeekBar) { p.set(key,start+bar.progress); show() }
            })
        },4)
    }
    private fun appearance() {
        card {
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
            put(CompositionView(this@ControlCenter,p).apply {
                render(sample.dropLast(1),word.code,Choices(listOf(word),menu.map { word.copy(text=it) }))
            },12)
        }
        if(page==0) {
            card("主题配色") {
                FuxiPrefs.palettes.chunked(2).forEachIndexed { row,palettes ->
                    line(9) {
                        palettes.forEachIndexed { j,t ->
                            val checked=FuxiPrefs.colors.indices.all { p.color(it)==Color.parseColor("#"+t[it+1]) }
                            val ind=row*2+j
                            put(chip("Aa    "+t[0]+if(checked) "  ✓" else "") { p.palette(ind); show() }.apply {
                                background=tile(Color.parseColor("#"+t[2]),13).apply { setStroke(dp(if(checked) 3 else 1),Color.parseColor("#"+t[5])) }
                                setTextColor(Color.parseColor("#"+t[3]))
                                minHeight=dp(56)
                            },if(j==0) 0 else 10,1f)
                        }
                    }
                }
            }
            card("显示内容") {
                toggle("显示整句编码","show_code",true,true)
                toggle("显示候选编码提示","show_tips",false,true)
                toggle("按输入方案着色","color_text",true,true)
            }
            card("键盘背景") {
                line {
                    button("选择图片",true) { pick("wallpaper") }
                    button("恢复默认") { File(filesDir,"wallpaper.jpg").delete(); show() }
                }
            }
        } else {
            card("文字") {
                listOf("编码","整句","候选").forEachIndexed { i,title ->
                    val key=listOf("code","text","menu")[i]
                    val font=key+"_font"
                    item(title+"字体",FuxiPrefs.fonts[p.number(font,0)]) {
                        AlertDialog.Builder(this@ControlCenter).setTitle(title+"字体")
                            .setItems(FuxiPrefs.fonts.toTypedArray()) { _,n -> p.set(font,n); show() }.show()
                    }
                    slider(title+"字号",key+"_size",if(i==0) 8 else 10,if(i==1) 60 else 40,listOf(15,21,20)[i])
                }
            }
            card("布局") {
                slider("每页候选数","menu_rows",3,12,7)
                slider("词组间距","gap",0,60,6)
                slider("圆角","radius",0,40,10)
                slider("键区高度","height",180,340,236)
                toggle("按键振动","haptics")
            }
        }
        card("自定义颜色") {
            FuxiPrefs.colors.forEachIndexed { i,title ->
                val hex="#%06X".format(p.color(i) and 0xffffff)
                line(8) {
                    put(label(title),0,1f)
                    put(chip("  $hex  ") {
                        val value=EditText(this@ControlCenter).apply { setText(hex); selectAll() }
                        AlertDialog.Builder(this@ControlCenter).setTitle(title+"  ·  #RRGGBB").setView(value)
                            .setPositiveButton("保存") { _,_ ->
                                val raw=value.text.toString().trim().removePrefix("#")
                                if(raw.matches(Regex("[a-fA-F0-9]{6}"))) { p.set("color$i",Color.parseColor("#$raw")); show() }
                                else toast("请输入六位十六进制颜色")
                            }.setNegativeButton("取消",null).show()
                    }.apply {
                        background=tile(p.color(i))
                        setTextColor(if(androidx.core.graphics.ColorUtils.calculateLuminance(p.color(i))>.35f) Color.BLACK else Color.WHITE)
                    })
                }
            }
        }
    }
    private fun schemes() {
        val modes=files.modes()
        card("当前方案") {
            note("轻点选择，键盘上点 ↻ 轮换，长按 ↻ 展开方案列表。")
            modes.forEach { m ->
                button(m.label+if(m.key==p.active) "   ✓" else "",m.key==p.active) { p.active=m.key; show() }
            }
        }
        card("参与伏羲混输的词库") {
            listOf("五笔 86","白霜拼音","英文").forEachIndexed { i,name ->
                val bit=1 shl i
                val mode=modes[i+1]
                line {
                    put(Switch(this@ControlCenter).apply {
                        text=name
                        textSize=15f
                        setTextColor(ink)
                        isChecked=p.mask and bit!=0
                        setOnClickListener {
                            val mask=p.mask xor bit
                            if(mask==0) { isChecked=true; toast("至少保留一个混输词库") }
                            else p.set("mask",mask)
                        }
                    },0,1f)
                    put(chip(" 导出 TSV ") { pick("scheme/"+mode.key,mode.key+".tsv") },14)
                }
            }
        }
        card("Rime 方案") {
            note("选择 ZIP，或多选 .schema.yaml、.dict.yaml 和相关配置。含子目录请用 ZIP。也可单独导入码表或「编码 + 制表符 + 词条」的 TSV。")
            button("导入方案或词表",true) { pick("import") }
            note("请只导入可信文件。支持原生表码与拼音方案，不执行 Lua。导出包含同包的方案和词典，不含个人数据。")
        }
        modes.filter { it.root!=null }.groupBy { it.root }.values.forEach { group ->
            val m=group.first()
            card(group.joinToString(" · ") { it.label }) {
                note(group.joinToString("  /  ") { it.id })
                line {
                    button("导出 ZIP",true) { pick("scheme/"+m.key,m.id+".zip") }
                    button("移除整包",red=true) {
                        confirm("移除此包内的 ${group.size} 个方案和词表？") {
                            work("正在移除…") {
                                if(group.any { it.key==p.active }) p.active="Mixed"
                                files.remove(m)
                                group.forEach { db.writableDatabase.delete("words","mode=?",arrayOf(it.key)) }
                            }
                        }
                    }
                }
            }
        }
    }
    private fun learning() {
        card("本机学习") {
            toggle("隐私模式","private",false)
            note("开启后暂停词频学习、个人排序、打字统计和样本采集。密码、网址和邮箱输入框直接输入。")
            toggle("学习词频与自造词","learn")
            toggle("本地模型排序","model_enabled")
            toggle("在本机保存选择样本","collect_trials",false)
            line {
                button("模型推理") { go(6) }
                button("数据导出") { go(5) }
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
                db.rows("SELECT word,code,mode,n,custom FROM words WHERE (instr(word,?)>0 OR instr(code,?)>0)$condition ORDER BY n DESC LIMIT 100",word,word)
            }) { list ->
                if(list.isEmpty()) note("暂无匹配词条。选择过的词会在这里显示。")
                else note("按词频显示前 100 条，轻点词条可忘记。")
                for(r in list) item(r[0]+"   ·   "+r[3]+" 次",r[1]+if(r[4]=="1") "    自造词" else "") {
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
    private fun samples() {
        card("保存范围") {
            note("默认关闭。启用后会在本机保存输入内容。导出的 JSONL 可能含敏感文字，请妥善保管。")
            toggle("保存编码、候选和选择","collect_trials",false)
            toggle("保存上屏整句","collect_sentences",false)
        }
        for((kind,title) in listOf("trials" to "选择样本","sentences" to "上屏整句")) {
            card(title) {
                query(this,{ db.rows("SELECT count(*) FROM samples WHERE kind=?",kind) }) { list ->
                    val count=list.first().first()
                    note("本机共 $count 条")
                    if(count!="0") line {
                        button("导出 JSONL",true) { pick(kind,"fuxi-$kind.jsonl") }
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
    private fun models() {
        card("本地推理") {
            toggle("启用模型排序","model_enabled",true,true)
            toggle("尝试使用 GPU 加速","gpu",false,true)
            val device=if(!p.flag("gpu",false)) "CPU" else when(Student.lastGpu) {
                true -> "GPU · OpenGL ES 3.1"
                false -> "GPU 不可用，已回退 CPU"
                null -> "下次排序时检测 GPU"
            }
            note("计算设备 · "+device)
            note(if(p.student) "伏羲候选整句在设备上评分。外部方案沿用方案自己的排序。" else "已关闭 · 使用译码器原始顺序")
        }
        card("选择推理模型") {
            val ids=listOf("builtin")+files.models.listFiles().orEmpty().filter { it.extension=="bin" }.map { it.name }
            for(id in ids) {
                val title=if(id=="builtin") "内置 Student  ·  四元" else id.removeSuffix(".bin")
                button(title+if(id==p.modelId) "  ✓" else "",id==p.modelId) {
                    p.set("model",id); p.set("model_enabled",true); show()
                }
                if(id!="builtin") button("删除 $title",red=true) {
                    confirm("删除这个已导入的模型？") {
                        if(p.modelId==id) p.set("model","builtin")
                        File(files.models,id).delete()
                        show()
                    }
                }
            }
            note("支持伏羲 Student 与 FuxiLang 四元、五元 NPZ。内置版本来自 20261214-133100-943615。")
            button("导入 NPZ 模型") { pick("model") }
        }
        card("自动释放") {
            slider("收起键盘后等待秒数","release",0,3600,60)
            note("点数字精确输入，0 秒立即卸载模型，最长等待 1 小时。")
        }
    }
    private fun english() {
        val selected=p.number("english_case",4)
        val examples=listOf("GitHub","GITHUB","github","Github","gitHub")
        card("上屏预览") {
            put(label("gitHub   →   "+examples[selected],24,accent,true),12)
            note("设置应用于伏羲混输和英文方案里的英文候选。回车始终保留原始编码。")
        }
        card("英文候选大小写") {
            listOf("词库原样","仅大写","仅小写","首字母大写","跟随输入").forEachIndexed { i,name ->
                button(name+"     "+examples[i],i==selected) { p.set("english_case",i); show() }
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
                            val label=if(id=="scheme") mapOf("pinyin" to "白霜拼音","wubi86" to "五笔 86","english" to "英文","phrase" to "自造词","raw" to "原文")[value] ?: value else value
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
