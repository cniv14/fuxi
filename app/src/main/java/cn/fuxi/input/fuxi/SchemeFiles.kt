package cn.fuxi.input.fuxi

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal val schemeExtensions=setOf("yaml","txt","tsv","json","ocd2","gram","lua")

/** One private directory per import. Only source data crosses the document boundary. */
internal class SchemeFiles(private val dir: File) {
    private val idPattern = Regex("[a-zA-Z0-9_][a-zA-Z0-9_-]{0,79}")
    private var count = 0
    private var total = 0L
    private val buffer = ByteArray(32768)

    fun add(name: String, input: InputStream) {
        if (name.endsWith(".zip", true)) ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                copy(entry.name, zip, entry.isDirectory)
            }
        } else copy(name, input, false)
    }

    private fun copy(path: String, input: InputStream, directory: Boolean) {
        require(++count <= 1500 && path.length in 1..300 && '\\' !in path &&
            path.trimEnd('/').split('/').none { it in listOf("..",".","") }) { "文件过多或路径不安全" }
        // Windows exporters may capitalize the extension. Normalize only TSV
        // inputs, whose names are consumed locally rather than by Rime references.
        val target = File(dir,if(path.endsWith(".tsv",true)) path.dropLast(4)+".tsv" else path)
        val allowed = !directory && target.extension in schemeExtensions &&
            path.split('/').none { it.startsWith(".") || it in listOf("build","sync","__MACOSX") || it.endsWith(".userdb") } &&
            target.name !in listOf("installation.yaml","user.yaml")
        if (allowed) {
            target.parentFile!!.mkdirs()
            require(target.createNewFile()) { "文件名重复 · $path" }
        }
        (if (allowed) target.outputStream() else null).use { output ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= 192L * 1024 * 1024) { "解压后超过 192 MB" }
                output?.write(buffer,0,n)
            }
        }
    }

    private fun unnest() {
        while (true) {
            val child = dir.listFiles()?.singleOrNull()?.takeIf { it.isDirectory } ?: break
            val tmp = File(dir.parentFile,"unwrap")
            check(child.renameTo(tmp))
            check(dir.delete() && tmp.renameTo(dir))
        }
    }

    private fun schemaField(file:File, key:String):String? {
        require(file.length()<=2_000_000) { "方案配置过大" }
        val pattern=Regex("^ +$key:[ \t]*([^#\r\n]+)")
        return file.useLines { lines ->
            lines.mapNotNull { pattern.find(it)?.groupValues?.get(1) }.firstOrNull()?.trim()?.trim('"','\'')
        }
    }

    private fun normalizeNames() {
        val schemas=dir.walkTopDown().filter { it.isFile && it.name.endsWith(".schema.yaml") }.toList()
        require(schemas.size<=32) { "一个 ZIP 最多含 32 个方案" }
        for(file in schemas) {
            val id=schemaField(file,"schema_id") ?: error("未识别到 schema_id · ${file.name}")
            require(idPattern.matches(id)) { "无效的方案标识 · $id" }
            val target=File(file.parentFile,"$id.schema.yaml")
            if(file!=target) require(!target.exists() && file.renameTo(target)) { "方案标识重复 · $id" }
        }
    }

    /** GitHub archives often wrap each scheme in its own directory.
     * Promote only directories that actually contain schemas. Dictionary
     * subdirectories stay relative to the schema that references them. */
    private fun discover() {
        val roots=dir.walkTopDown().filter { it.isFile && it.name.endsWith(".schema.yaml") }
            .map { it.parentFile!! }.distinct().filterNot { it==dir }
            .sortedByDescending { it.path.length }.toList()
        fun move(source:File,target:File) {
            if(!target.exists()) {
                check(source.renameTo(target))
            } else if(source.isDirectory && target.isDirectory) {
                source.listFiles().orEmpty().forEach { move(it,File(target,it.name)) }
            } else if(source.isFile && target.isFile && source.length()==target.length() &&
                source.length()<1_000_000 && source.readBytes().contentEquals(target.readBytes())) {
                check(source.delete())
            } else error("多个方案含同名配置，请分包导入 · ${source.name}")
        }
        for(folder in roots) {
            folder.listFiles().orEmpty().forEach { source ->
                val target=File(dir,source.name)
                require(!folder.toPathCompat().startsWith(target.toPathCompat())) { "方案目录重名" }
                move(source,target)
            }
        }
    }
    private fun File.toPathCompat()=absolutePath+File.separator

    private fun table(id: String, label: String) {
        require(idPattern.matches(id))
        File(dir,"$id.schema.yaml").writeText("""
            schema:
              schema_id: $id
              name: "$label"
              version: "1"
            engine:
              processors: [speller, selector, express_editor]
              segmentors: [abc_segmentor, fallback_segmentor]
              translators: [table_translator]
            speller:
              alphabet: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            translator:
              dictionary: $id
              enable_user_dict: false
              enable_sentence: true
        """.trimIndent()+"\n")
    }

    private fun convert(file: File, index: Int) {
        val id = "table_$index"
        val dest = File(dir,"$id.dict.yaml")
        require(!dest.exists())
        var lines = 0
        dest.bufferedWriter().use { w ->
            w.write("---\nname: $id\nversion: '1'\nsort: original\ncolumns: [text, code]\n...\n")
            var first=true
            file.forEachLine { line ->
                val row=if(first) line.removePrefix("\uFEFF") else line
                first=false
                val pair = row.split('\t',limit=3)
                if (pair.size >= 2 && pair[0].length in 1..64 && pair[0].all { it.isLetterOrDigit() } &&
                    pair[1].length in 1..256) {
                    w.write(pair[1]+"\t"+pair[0]+"\n")
                    lines++
                }
            }
        }
        require(lines > 0) { "TSV 需要两列，编码和词条之间用制表符分隔" }
        table(id,file.nameWithoutExtension.filter { it.isLetterOrDigit() || it=='_' }.take(30).ifEmpty { id })
        check(file.delete())
    }

    fun prepare(supplement:Boolean=false): Map<String,String> {
        if(!supplement) unnest()
        normalizeNames()
        discover()
        fun files(suffix: String) = dir.listFiles().orEmpty().filter { it.name.endsWith(suffix) && it.isFile }
        if(!supplement && files(".schema.yaml").isEmpty()) files(".tsv").sortedBy { it.name }.forEachIndexed { i,file -> convert(file,i) }
        if (!supplement && files(".schema.yaml").isEmpty()) {
            for (file in files(".dict.yaml")) {
                val id = file.name.removeSuffix(".dict.yaml")
                table(id,id)
            }
        }
        val schemas = files(".schema.yaml")
        require(supplement || schemas.size in 1..32) { "ZIP 中需要 1 至 32 个 Rime 方案或码表" }
        dir.walkTopDown().filter { it.isFile && it.extension=="yaml" }.forEach { file ->
            file.bufferedReader().use { reader ->
                var size = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.trim()=="...") break
                    size += line.length
                    require(size < 2_000_000 && "../" !in line && "..\\" !in line &&
                        !RegexForPaths.containsMatchIn(line)) { "配置不安全或过大 · ${file.name}" }
                }
            }
        }
        val result = schemas.sortedBy { it.name }.associate { file ->
            val id=file.name.removeSuffix(".schema.yaml")
            id to (schemaField(file,"name") ?: id).take(36)
        }
        if(supplement) return result
        val defaults = File(dir,"default.yaml")
        if (!defaults.exists()) defaults.writeText("config_version: '1'\nschema_list:\n"+
            result.keys.joinToString("") { "  - schema: $it\n" }+"menu:\n  page_size: 9\n")
        return result
    }

    fun export(output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            dir.walkTopDown().filter { it.isFile && it.extension in schemeExtensions }.forEach {
                zip.putNextEntry(ZipEntry(it.relativeTo(dir).invariantSeparatorsPath))
                it.inputStream().use { stream -> stream.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    companion object {
        private val RegexForPaths = Regex("""^\s*(dictionary|user_dict|db_name|opencc_config|__include|__patch)\s*:\s*['"]?/""")
    }
}
