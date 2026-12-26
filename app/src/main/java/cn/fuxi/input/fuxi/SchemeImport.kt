package cn.fuxi.input.fuxi

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal data class ImportPlan(val files:Map<String,File>,val schemas:List<String>,val missing:Set<String>)

/** Resolve a closed set of files. Copy dependencies into the new package,
 * so removing or editing the donor cannot break the selected schemas. */
internal class SchemeImport(private val sources:List<File>) {
    private val indexes=sources.map { dir ->
        dir.walkTopDown().filter { it.isFile && it.extension in schemeExtensions }
            .associateBy { it.relativeTo(dir).invariantSeparatorsPath }
    }
    private fun find(name:String):File? {
        for(index in indexes) {
            index[name]?.let { return it }
            index.entries.singleOrNull { it.key.endsWith("/"+name) }?.let { return it.value }
        }
        return null
    }

    fun resolve(selected:List<String>):ImportPlan {
        require(selected.isNotEmpty()) { "请至少选择一个方案" }
        val files=linkedMapOf<String,File>()
        val missing=linkedSetOf<String>()
        val deployed=linkedSetOf<String>()
        var size=0L
        fun include(name:String,optional:Boolean=false,depth:Int=0) {
            require(depth<64 && name.length in 1..300 && '\\' !in name &&
                name.split('/').none { it.isEmpty() || it.startsWith('.') || ':' in it }) { "无效的依赖路径 · $name" }
            if(name in files || name in missing) return
            val source=find(name)
            if(source==null) {
                if(!optional) {
                    require(missing.size<1500) { "依赖数量过多" }
                    missing.add(name)
                }
                return
            }
            size+=source.length()
            require(size<=192L*1024*1024 && files.size<1500) { "方案和依赖合计超过导入限制" }
            files[name]=source
            if(name.endsWith(".json")) {
                require(name.startsWith("opencc/") && source.length()<=1_000_000) { "无效的 OpenCC 配置" }
                // OpenCC resolves dictionary files relative to the JSON directory.
                fun dictionaries(node:Any?,level:Int) {
                    require(level<32) { "OpenCC 配置嵌套过深" }
                    when(node) {
                        is JSONArray -> for(i in 0 until node.length()) dictionaries(node.get(i),level+1)
                        is JSONObject -> for(key in node.keys()) {
                            if(key!="file") dictionaries(node.get(key),level+1)
                            else {
                                val path=node.getString(key)
                                require(path.substringAfterLast('.') in setOf("ocd2","txt") && path.none { it.isISOControl() }) {
                                    "不支持的 OpenCC 字典 · $path"
                                }
                                include(name.substringBeforeLast('/')+"/"+path,false,depth+1)
                            }
                        }
                    }
                }
                val config=try { JSONObject(source.readText()) } catch(_:StackOverflowError) { error("OpenCC 配置嵌套过深") }
                dictionaries(config,0)
                return
            }
            if(!name.endsWith(".yaml")) return
            val header=source.bufferedReader().use { reader ->
                buildString {
                    while(true) {
                        val line=reader.readLine() ?: break
                        if(line.trim()=="...") break
                        appendLine(line)
                        require(length<=2_000_000) { "配置过大 · $name" }
                    }
                }
            }
            val refs=try { NativeRime.references(header.encodeToByteArray()).decodeToString() }
                catch(_:IllegalArgumentException) { error("无法读取 YAML · $name") }
            for(line in refs.lineSequence().filter { it.isNotEmpty() }) {
                val key=line.substringBefore('\t')
                val value=line.substringAfter('\t').trim()
                if(key=="opencc_config" || key=="grammar/language") {
                    if(key=="opencc_config") {
                        require(value.endsWith(".json")) { "请使用 OpenCC JSON 配置" }
                        include("opencc/$value",false,depth+1)
                    } else include(value.removeSuffix(".gram")+".gram",false,depth+1)
                    continue
                }
                val base=value.substringBefore(':').removeSuffix("?")
                if(base.isEmpty() || base.startsWith('/')) continue
                val target=when(key) {
                    "dependencies" -> base.removeSuffix(".schema")+".schema.yaml"
                    "dictionary","import_tables" -> base.removeSuffix(".dict.yaml")+".dict.yaml"
                    "import_preset","__include","__patch" -> base.removeSuffix(".yaml")+".yaml"
                    else -> continue
                }
                include(target,value.endsWith('?') || base.endsWith(".custom"),depth+1)
            }
            if(name.endsWith(".schema.yaml")) {
                val id=name.removeSuffix(".schema.yaml")
                include("$id.custom.yaml",true,depth+1)
                deployed.add(id)
            }
        }
        include("default.yaml",true)
        include("default.custom.yaml",true)
        selected.forEach { include("$it.schema.yaml") }
        // Never borrow executable code from an unrelated installed scheme.
        for(path in indexes.first().keys)if(path=="rime.lua" || path.startsWith("lua/") && path.endsWith(".lua"))include(path)
        return ImportPlan(files,deployed.toList(),missing)
    }

    fun install(plan:ImportPlan,root:File,selected:List<String>):Map<String,String> {
        require(plan.missing.isEmpty())
        val dst=File(root,"source")
        check(dst.mkdirs() && File(root,"user").mkdirs())
        for((name,source) in plan.files) source.copyTo(File(dst,name))
        val ids=SchemeFiles(dst).prepare()
        require(ids.keys.containsAll(selected)) { "方案标识不匹配" }
        val defaults=File(dst,"default.yaml")
        val schemaRow=Regex("""^\s*-\s*schema:\s*['"]?([a-zA-Z0-9_-]+)['"]?\s*(#.*)?$""")
        defaults.writeText(defaults.readLines().filterNot { line ->
            schemaRow.matchEntire(line)?.let { it.groupValues[1] !in ids } ?: false
        }.joinToString("\n")+"\n")
        for(id in plan.schemas) NativeRime.deploy(root,id)
        return ids.filterKeys { it in selected }
    }
}
