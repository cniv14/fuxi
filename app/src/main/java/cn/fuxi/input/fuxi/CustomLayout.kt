package cn.fuxi.input.fuxi

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal data class KeyRow(val keys:List<Key>, val inset:Float=0f,val weight:Float=1f)
internal data class Position(val row:Int,val column:Int)
internal data class Slot(val pos:Position,val left:Int,val top:Int,val right:Int,val bottom:Int) {
    val center get()=(left+right)/2f
}

/** Grid slots or freeform rectangles, always independent of physical screen size. */
internal data class KeyPage(val rows:List<KeyRow>,val boxes:List<KeyBox>?=null) {
    init {
        if(boxes!=null) require(rows.size==1 && boxes.isNotEmpty() && boxes.size==rows.single().keys.size)
        else require(rows.size in 1..7)
        require(rows.all { (boxes!=null || it.keys.size in 1..14) && it.inset in 0f..3f && it.weight in .5f..3f &&
            it.keys.all { k -> k.width in .5f..8f && k.before in 0f..4f && k.main.isNotEmpty() } })
    }

    // Page edits produce a new instance. Keep the persisted heatmap ID stable
    // across rebuilds without serializing and hashing the same keys each time.
    private val usageId by lazy {
        val fingerprint=rows.joinToString("\n") { row -> row.keys.joinToString("|") { "${it.main.length}:${it.main}" } }
        val geometry=boxes?.joinToString("|",prefix="\n") { "${it.x},${it.y},${it.w},${it.h}" }.orEmpty()
        val bytes=java.security.MessageDigest.getInstance("SHA-256").digest((fingerprint+geometry).toByteArray())
        val hex="0123456789abcdef"
        buildString(24) {
            for(i in 0 until 12) {
                val value=bytes[i].toInt() and 255
                append(hex[value ushr 4])
                append(hex[value and 15])
            }
        }
    }
    fun usageKind(page:KeyboardPage)="key/${page.name}/$usageId"

    operator fun get(pos:Position) = rows[pos.row].keys[pos.column]
    fun change(r:Int,row:KeyRow)=copy(rows=rows.toMutableList().apply { set(r,row) })
    fun replace(pos:Position,key:Key):KeyPage {
        val row=rows[pos.row]
        return change(pos.row,row.copy(keys=row.keys.toMutableList().apply { set(pos.column,key) }))
    }

    fun slots(width:Int,height:Int):List<Slot> = boxes?.mapIndexed { i,b -> b.slot(i,width,height) } ?: buildList {
        val total=rows.sumOf { it.weight.toDouble() }
        var y=0.0
        rows.forEachIndexed { r,row ->
            val top=(height*y/total).roundToInt()
            y+=row.weight
            val bottom=(height*y/total).roundToInt()
            val unit=width/(row.keys.sumOf { (it.width+it.before).toDouble() }.toFloat()+2*row.inset)
            var x=row.inset
            row.keys.forEachIndexed { c,key ->
                x+=key.before
                val left=(x*unit).roundToInt()
                x+=key.width
                add(Slot(Position(r,c),left,top,(x*unit).roundToInt(),bottom))
            }
        }
    }

    fun snap(from:Position,x:Float,y:Float,width:Int,height:Int):Position {
        val all=slots(width,height)
        val r=all.firstOrNull { y<it.bottom }?.pos?.row ?: rows.lastIndex
        if(r!=from.row && rows[r].keys.size>=14) return from
        val cells=all.filter { it.pos.row==r }
        val col=if(r==from.row) cells.minBy { kotlin.math.abs(it.center-x) }.pos.column
            else cells.count { it.center<x }
        return Position(r,col)
    }

    fun move(from:Position,to:Position):Pair<KeyPage,Position> {
        if(from==to) return this to from
        val list=rows.toMutableList()
        val source=list[from.row]
        val key=this[from]
        list[from.row]=source.copy(keys=source.keys.toMutableList().apply { removeAt(from.column) })
        val target=list[to.row]
        list[to.row]=target.copy(keys=target.keys.toMutableList().apply { add(to.column,key) })
        val empty=list[from.row].keys.isEmpty()
        if(empty) list.removeAt(from.row)
        val result=if(empty && from.row<to.row) to.copy(row=to.row-1) else to
        return KeyPage(list) to result
    }
}

internal enum class KeyboardPage(val title:String) { Letters("字母页"), Numbers("数字页"), Edit("编辑页") }

internal data class CustomLayout(val letters:KeyPage,val numbers:KeyPage,val edit:KeyPage=defaultEdit,
    val screens:Map<String,KeyPage> = emptyMap(),val toolbar:List<String> = ToolbarItems.defaults,
    val wallpaper:String="legacy") {
    fun remapIcons(ids:Map<String,String>):CustomLayout {
        if(ids.isEmpty()) return this
        fun remap(page:KeyPage)=page.copy(rows=page.rows.map { row ->
            row.copy(keys=row.keys.map { key -> ids[key.image]?.let { key.copy(image=it) } ?: key })
        })
        return copy(letters=remap(letters),numbers=remap(numbers),edit=remap(edit),
            screens=screens.mapValues { remap(it.value) })
    }
    fun links(id:String):Boolean {
        val action="page:$id"
        return action in toolbar || (listOf(letters,numbers,edit)+screens.filterKeys { it!=id }.values).any { page ->
            page.rows.any { row -> row.keys.any { k ->
                action in listOf(k.main,k.up,k.down,k.hold) || action in k.wheel
            } }
        }
    }
    fun picture(root:java.io.File):java.io.File?=when {
        wallpaper=="legacy" -> java.io.File(root,"wallpaper.jpg")
        wallpaper.matches(Regex("[a-f0-9]{32}")) -> java.io.File(root,"backgrounds/$wallpaper.jpg")
        else -> null
    }?.takeIf { it.isFile }

    operator fun get(page:KeyboardPage)=when(page) {
        KeyboardPage.Letters -> letters
        KeyboardPage.Numbers -> numbers
        KeyboardPage.Edit -> edit
    }
    fun replace(page:KeyboardPage,keys:KeyPage)=when(page) {
        KeyboardPage.Letters -> copy(letters=keys)
        KeyboardPage.Numbers -> copy(numbers=keys)
        KeyboardPage.Edit -> copy(edit=keys)
    }
    fun encode():String {
        fun pack(page:KeyPage)=JSONArray().apply {
            for(row in page.rows) {
                val keys=JSONArray()
                for(k in row.keys) keys.put(JSONObject().put("tap",k.main).put("width",k.width.toDouble())
                    .put("wheel",JSONArray(k.wheel)).put("image",k.image).put("upperCaption",k.upperCaption).put("lowerCaption",k.lowerCaption)
                    .put("caption",k.caption).put("up",k.up).put("down",k.down).put("hold",k.hold).put("group",k.more).put("before",k.before.toDouble()))
                val data=JSONObject().put("inset",row.inset.toDouble()).put("keys",keys).put("weight",row.weight.toDouble())
                page.boxes?.let { boxes ->
                    data.put("boxes",JSONArray().apply {
                        for(b in boxes) put(JSONArray(listOf(b.x,b.y,b.w,b.h)))
                    })
                }
                put(data)
            }
        }
        val extra=JSONObject()
        screens.forEach { (id,page) -> extra.put(id,pack(page)) }
        return JSONObject().put("version",9).put("letters",pack(letters)).put("numbers",pack(numbers)).put("edit",pack(edit))
            .put("screens",extra).put("toolbar",toolbar.joinToString(",")).put("wallpaper",wallpaper).toString()
    }
    companion object {
        fun validId(id:String)=id.length in 1..24 && id.all { it.isLetterOrDigit() || it in "_-" }
        fun blankScreen()=KeyPage(listOf(
            KeyRow(listOf(Key("Clipboard",caption="剪贴板"),Key("Phrases",caption="常用语"))),
            KeyRow(listOf(Key("ABC",caption="返回"),Key(" ", "↑","↓",width=2f),Key("⌫")))
        ))
        private val previousEdit=KeyPage(listOf(
            listOf("Sel","Copy","Cut","Paste","Clipboard"),
            listOf("Home","Left","Up","Right","End"),
            listOf("Undo","Redo","Down","Del","⌫"),
            listOf("ABC","Tab","Esc"," ","↵")
        ).map { row -> KeyRow(row.map { action ->
            Key(action,caption=when(action) {
                "ABC" -> "返回"
                " " -> "空格"
                "⌫","↵" -> ""
                else -> Bindings.name(action,emptyMap())
            }).withTap(action)
        }) })
        private val defaultEdit=KeyPage(listOf(
            previousEdit.rows.first(),
            KeyRow(listOf(Key("Home",caption="行首"),Key("Undo",caption="撤销"),
                Key("Stick",width=2f),Key("Redo",caption="重做"),Key("End",caption="行尾")),weight=1.7f),
            KeyRow(listOf(Key("ABC",caption="返回"),Key("Del",caption="向后删"),
                Key(" ","↑","↓",width=1.6f,caption="空格"),Key("⌫"),Key("↵")))
        ))
        val builtIns get()=linkedMapOf("全键盘" to default,"九宫格" to nine,"经典数字" to classic)
        fun starter()=default.copy(letters=KeyPage(listOf(
            KeyRow(listOf(Key("a"),Key("b"),Key("c"))),
            KeyRow(listOf(Key("123"),Key(" ","↑","↓",2f),Key("⌫"),Key("↵")))
        )))
        private fun initial(rows:List<List<Key>>)=KeyPage(rows.mapIndexed { i,keys ->
            KeyRow(keys,if(i==1) .5f else 0f)
        })
        // The new keys use exactly the two half-unit margins of the stock row.
        private val oldLetters=initial(FuxiLayout.rows)
        private val extended=oldLetters.change(1,KeyRow(
            listOf(Key("分词",width=.5f))+FuxiLayout.rows[1]+Key("锁定",width=.5f)))
        val default=CustomLayout(extended,KeyPage(FuxiLayout.numbers.map { KeyRow(it) }))
        private val minimal by lazy {
            fun letters(text:String,hints:String)=text.zip(hints){ letter,hint ->
                Key(letter.toString(),up=hint.toString(),hold=hint.toString())
            }
            val alphabet=KeyPage(listOf(
                KeyRow(letters("qwertyuiop","1234567890")),
                KeyRow(letters("asdfghjkl","@#%&*()-+"),inset=.5f),
                KeyRow(listOf(Key("⇧",width=1.5f))+letters("zxcvbnm","~/:;!?_")+Key("⌫",width=1.5f)),
                KeyRow(listOf(Key("123",width=1.3f),Key("符号",caption="符号"),Key("，"),Key(" ",width=3f),
                    Key("。"),Key("language",width=1.3f,caption="中英"),Key("↵",width=1.4f)))
            ))
            val digits=KeyPage(FuxiLayout.numbers.map { row ->
                KeyRow(row.map { Key(it.main,width=it.width,caption=if(it.main=="符号") "符号" else it.caption) })
            })
            CustomLayout(alphabet,digits,toolbar=listOf("tools","Layouts","Emoji","Clipboard","Voice","hide"))
        }
        private val minimalNine by lazy {
            val groups=FuxiLayout.nine.take(3).map { row ->
                KeyRow(row.map { key ->
                    val hint=key.up.takeIf { it.singleOrNull()?.isDigit()==true }.orEmpty()
                    Key(key.main,up=hint,hold=hint,width=key.width,caption=when(key.main){
                        "符号" -> "符号"
                        "锁定","分词" -> key.main
                        else -> if(key.main.startsWith("letters:")) key.main.drop(8).uppercase() else ""
                    })
                })
            }
            minimal.copy(letters=KeyPage(groups+KeyRow(listOf(Key("123"),Key("qwerty",caption="26键"),
                Key(" ",width=2.5f),Key("。",up="0",hold="0"),Key("language",caption="中英"),Key("↵")))))
        }
        fun forInput(saved:String,simple:Boolean,nineKey:Boolean=false)=when {
            !simple -> read(saved)
            nineKey -> minimalNine
            else -> minimal
        }
        val nine=CustomLayout(KeyPage(FuxiLayout.nine.map { KeyRow(it) }),default.numbers)
        val classic=CustomLayout(default.letters,initial(FuxiLayout.classicNumbers))
        fun read(value:String)=parse(value,false)
        fun imported(value:String)=parse(value,true)

        fun checkRestore(settings:JSONObject,presets:JSONObject) {
            for(key in listOf("key_layout","last_layout")) if(settings.has(key)) {
                val value=settings.get(key)
                require(value is String) { "布局设置格式错误" }
                if(value.isNotEmpty()) imported(value)
            }
            for(name in presets.keys()) {
                val value=presets.get(name)
                require(value is String) { "布局预设格式错误" }
                imported(value)
            }
            if(settings.has("checked")) {
                val modes=settings.get("checked")
                require(modes is JSONArray && (0 until modes.length()).all { modes.get(it) is String }) { "方案列表格式错误" }
            }
            for(key in listOf("minimal_keyboard","minimal_nine","private","pure_rime")) {
                require(!settings.has(key) || settings.get(key) is Boolean) { "键盘开关格式错误" }
            }
        }

        private fun parse(value:String,strict:Boolean):CustomLayout {
            if(!strict && value.isEmpty()) return default
            return try {
                val root=JSONObject(value)
                fun page(name:String,source:JSONObject=root):KeyPage {
                    val array=source.getJSONArray(name)
                    val boxes=array.getJSONObject(0).optJSONArray("boxes")?.let { arr ->
                        List(arr.length()) { i -> arr.getJSONArray(i).let { KeyBox(it.getInt(0),it.getInt(1),it.getInt(2),it.getInt(3)) } }
                    }
                    return KeyPage(List(array.length()) { r ->
                        val row=array.getJSONObject(r)
                        val keys=row.getJSONArray("keys")
                        KeyRow(List(keys.length()) { c ->
                            val o=keys.getJSONObject(c)
                            Key(o.getString("tap"),o.optString("up"),o.optString("down"),
                                o.getDouble("width").toFloat(),o.optString("group"),o.optString("caption"),o.optString("hold"),
                                o.optDouble("before",0.0).toFloat(),
                                if(o.isNull("upperCaption")) null else o.getString("upperCaption"),
                                if(o.isNull("lowerCaption")) null else o.getString("lowerCaption"),o.optString("image"),
                                o.optJSONArray("wheel")?.let { list ->
                                    List(list.length()) { list.getString(it) }.takeIf(::validWheel)
                                }.orEmpty())
                        },row.optDouble("inset",0.0).toFloat(),row.optDouble("weight",1.0).toFloat())
                    },boxes)
                }
                val numbers=page("numbers")
                val prior=root.optInt("version",1)<6
                val unchanged=root.optInt("version",1)==1 && numbers==classic.numbers ||
                    prior && numbers==KeyPage(FuxiLayout.previousNumbers.map { KeyRow(it) })
                val edit=if(root.has("edit")) page("edit") else defaultEdit
                val letters=page("letters")
                val upgrade=root.optInt("version",1)<3 && letters.rows.getOrNull(1)==oldLetters.rows[1] &&
                    letters.rows.flatMap { it.keys }.none { it.main=="分词" || it.main=="锁定" }
                val migrated=if(upgrade) letters.change(1,extended.rows[1]) else letters
                val oldBottom=Position(3,0)
                val previousStock=extended.replace(oldBottom,extended[oldBottom].copy(down=""))
                val stock=previousStock.replace(oldBottom,previousStock[oldBottom].copy(hold=""))
                val screens=linkedMapOf<String,KeyPage>()
                root.optJSONObject("screens")?.let { extra ->
                    extra.keys().forEach { id -> if(validId(id)) screens[id]=page(id,extra) }
                }
                CustomLayout(if(migrated==previousStock || upgrade && migrated==stock) extended else migrated,
                    if(unchanged) default.numbers else numbers,if(prior && edit==previousEdit) defaultEdit else edit,
                    screens,ToolbarItems.read(root.optString("toolbar"),screens.keys),root.optString("wallpaper","legacy"))
            } catch(e:Exception) {
                if(strict) throw IllegalArgumentException("布局数据无效，未替换现有布局",e)
                default
            }
        }
    }
}

internal object Bindings {
    val categories=linkedMapOf(
        "数字与标点" to "1234567890,.!?;:+-*/=@#%()".associate { it.toString() to it.toString() },
        "输入与候选" to linkedMapOf("Voice" to "语音","Polish" to "润色","分词" to "分词","锁定" to "锁定"," " to "空格","⌫" to "退格","↵" to "回车","⇧" to "Shift","Tab" to "Tab",
            "Esc" to "取消编码","nextPage" to "下一页","prevPage" to "上一页","，" to "逗号","。" to "句号"),
        "键盘与面板" to linkedMapOf("t9" to "九宫格","qwerty" to "全键盘","Unicode" to "Unicode 与十六进制","123" to "数字键盘","ABC" to "字母键盘","Emoji" to "表情","符号" to "符号",
            "Edit" to "编辑面板","Layouts" to "切换布局","Clipboard" to "剪贴板","Phrases" to "常用语","language" to "切换中英","reload" to "刷新方案","punct" to "中英符号","width" to "全角半角","schemes" to "选择方案",
            "settings" to "设置","hide" to "收起键盘","picker" to "系统输入法"),
        "光标与编辑" to linkedMapOf("Left" to "←","Right" to "→","Up" to "↑","Down" to "↓","Home" to "行首",
            "End" to "行尾","Del" to "向后删除","Sel" to "全选","Copy" to "复制","Paste" to "粘贴","Cut" to "剪切",
            "Undo" to "撤销","Redo" to "重做"),
        "选择候选" to (1..12).associate { "pick:$it" to "候选 $it" }
    )
    val components=linkedMapOf("Stick" to "方向摇杆","Trackpad" to "触控板","Spacer" to "留白",
        "Layouts" to "切换布局","Phrases" to "常用语","Clipboard" to "剪贴板","language" to "中英切换",
        "punct" to "中英标点","width" to "全半角","Emoji" to "表情","符号" to "符号面板")
    fun component(action:String)=when(action) {
        "Stick","Trackpad" -> Key(action,width=2.5f)
        "Spacer" -> Key(action,width=.75f)
        else -> Key(action,width=1.5f,caption=components[action].orEmpty())
    }
    val names=components+categories.values.flatMap { it.entries }.associate { it.key to it.value }
    fun name(action:String,titles:Map<String,String>):String=when {
        action.startsWith("letters:") -> action.drop(8).uppercase()
        action.startsWith("rime:") -> rimeBinding(action)?.let { (_,mask) ->
            (if(mask==0) "" else modifierNames[mask]+" + ")+action.split(':',limit=3).last().let { if(it==" ") "空格" else it }
        } ?: "Rime"
        action.startsWith("page:") -> action.drop(5)
        action.startsWith("mode:") -> titles[action.drop(5)] ?: "方案已移除"
        action.startsWith("text:") -> action.drop(5)
        action.startsWith("code:") -> action.drop(5)
        else -> names[action] ?: action
    }
    fun spoken(action:String,display:String):String=when(action) {
        " " -> if(display.isBlank() || display=="空格") "空格" else "空格，$display"
        "Left" -> "光标左移"
        "Right" -> "光标右移"
        "Up" -> "光标上移"
        "Down" -> "光标下移"
        else -> names[action]?.takeUnless { it==action } ?: display
    }
    fun face(action:String,titles:Map<String,String>)=when {
        action=="Unicode" -> "U+"
        action.startsWith("pick:") -> action.drop(5)
        action in listOf("⌫","↵","⇧","123","ABC","，","。","Emoji","Edit","Undo","Redo","Home","End","Copy","Paste","Cut","Sel","Del","Esc") -> action
        else -> name(action,titles)
    }
    fun blocked(code:Char,wubiOnly:Boolean,direct:Boolean)=
        wubiOnly && !direct && code.lowercaseChar()=='z'
}

/** Stable actions rather than positions so upgrades keep the user's order. */
internal object ToolbarItems {
    val defaults=listOf("picker","reload","settings","Clipboard","Layouts","theme","width","punct","hide")
    val labels=linkedMapOf("Unicode" to "U+","Voice" to "语音","Polish" to "润色","picker" to "切换输入法","reload" to "刷新方案","settings" to "设置",
        "Clipboard" to "剪贴板","Layouts" to "布局","theme" to "主题","width" to "全半角","punct" to "中英符",
        "hide" to "收起","Phrases" to "常用语","Edit" to "编辑","language" to "中英",
        "schemes" to "方案","Emoji" to "表情","符号" to "符号","123" to "数字","ABC" to "字母",
        "t9" to "九宫格","qwerty" to "全键盘","Paste" to "粘贴","Undo" to "撤销","Redo" to "重做")
    fun read(raw:String,pages:Set<String> = emptySet())=raw.split(',').filter {
        it in labels || it.startsWith("page:") && it.drop(5) in pages
    }.distinct().take(9).ifEmpty { defaults }
}
