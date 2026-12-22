package cn.fuxi.input.fuxi

import java.io.File
import org.json.JSONObject

/** Test a complete new deployment before replacing a live Rime package.
 * Keep the package ID (and therefore bindings and learned words) stable. */
internal object SchemeUpdate {
    private fun backup(root:File)=File(root.parentFile,".backup-"+root.name)

    @Synchronized fun packages(home:File):List<File> {
        val folders=home.listFiles().orEmpty()
        for(dir in folders.filter { it.name.startsWith(".backup-") }) {
            val root=File(home,dir.name.removePrefix(".backup-"))
            if(!root.exists()) check(dir.renameTo(root))
        }
        return home.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }.sortedBy { it.name }
    }

    /** Validate and deploy only inside the staging directory before any live files are replaced. */
    @Synchronized fun prepareRestore(root:File) {
        val manifest=File(root,"ready.json")
        require(manifest.length() in 1..1048576) { "方案清单不完整" }
        val ids=JSONObject(manifest.readText()).keys().asSequence().toList()
        val source=File(root,"source")
        val known=SchemeFiles(source).prepare()
        require(ids.isNotEmpty() && ids.all { it in known && it.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_-]{0,79}")) })
        val plan=SchemeImport(listOf(source)).resolve(ids)
        require(plan.missing.isEmpty()) { "配置缺少方案依赖 · "+plan.missing.joinToString() }
        val user=File(root,"user")
        if(!user.isDirectory) check(user.mkdirs())
        File(user,"build").deleteRecursively()
        try { for(id in plan.schemas) NativeRime.deploy(root,id) }
        finally { NativeRime.run("","","",false) }
    }

    @Synchronized private fun replace(root:File,stage:File) {
        val old=backup(root)
        if(old.exists()) check(old.deleteRecursively())
        check(root.renameTo(old))
        if(!stage.renameTo(root)) {
            check(old.renameTo(root))
            error("无法保存方案")
        }
    }

    /** A null document removes only one schema. Never guess which dictionaries
     * are shared. Keep all of them when another schema remains. */
    fun change(root:File,id:String,document:String?,settings:IntArray?=null) {
        val current=JSONObject(File(root,"ready.json").readText())
        require(current.has(id) && id.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_-]{0,79}")))
        require(document!=null || settings!=null || current.length()>1)
        val expected=File(root,"source").listFiles().orEmpty().filter { it.name.endsWith(".schema.yaml") }
            .map { it.name.removeSuffix(".schema.yaml") }.toMutableSet()
        val stage=File.createTempFile(".edit-",".tmp",root.parentFile)
        check(stage.delete() && stage.mkdir())
        try {
            val source=File(stage,"source")
            check(File(root,"source").copyRecursively(source))
            val schema=File(source,"$id.schema.yaml")
            if(settings!=null) {
                val file=File(source,"$id.custom.yaml")
                require(file.length()<=2_000_000)
                val original=if(file.exists()) file.readBytes() else byteArrayOf()
                file.writeBytes(NativeRime.settings(original,settings))
            } else if(document!=null) {
                require(document.toByteArray().size<=2_000_000 && document.isNotBlank()) { "配置为空或超过 2 MB" }
                schema.writeText(document)
            } else {
                current.remove(id)
                val retained=SchemeImport(listOf(source)).resolve(current.keys().asSequence().toList())
                if(id !in retained.schemas) {
                    expected.remove(id)
                    check(schema.delete())
                }
                val defaults=File(source,"default.yaml")
                if(defaults.exists()) {
                    val row=Regex("""^[ \t]*-[ \t]*schema:[ \t]*['"]?$id['"]?[ \t]*(#.*)?$""")
                    defaults.writeText(defaults.readLines().filterNot { row.matches(it) }.joinToString("\n")+"\n")
                }
            }
            val ids=SchemeFiles(source).prepare()
            require(ids.keys==expected) { "修改时请保留原来的 schema_id" }
            val plan=SchemeImport(listOf(source)).resolve(current.keys().asSequence().toList())
            require(plan.missing.isEmpty()) { "缺少依赖 · "+plan.missing.joinToString() }
            val user=File(stage,"user").apply { mkdirs() }
            NativeRime.run("","","",false)
            File(root,"user").listFiles().orEmpty().filterNot { it.name=="build" }.forEach {
                check(it.copyRecursively(File(user,it.name)))
            }
            for(key in plan.schemas) NativeRime.deploy(stage,key)
            if(settings!=null) {
                val actual=rimeValues(stage,id)
                settings.forEachIndexed { i,value ->
                    if(value>=0) check(actual[i]==(if(i<4) (value==1).toString() else value.toString())) {
                        "方案未应用修改，请检查自定义补丁"
                    }
                }
            }
            NativeRime.run("","","",false)
            File(stage,"ready.json").writeText(JSONObject(ids.filterKeys { current.has(it) }).toString())
            replace(root,stage)
            backup(root).deleteRecursively()
        } finally {
            if(stage.exists()) {
                runCatching { NativeRime.run("","","",false) }
                stage.deleteRecursively()
            }
        }
    }
}
