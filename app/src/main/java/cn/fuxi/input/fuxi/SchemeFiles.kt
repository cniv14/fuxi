package cn.fuxi.input.fuxi

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        val target = File(dir,path)
        val allowed = !directory && path.substringAfterLast('.') in listOf("yaml","txt","tsv") &&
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
            file.forEachLine { row ->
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

    fun prepare(): Map<String,String> {
        unnest()
        fun files(suffix: String) = dir.listFiles().orEmpty().filter { it.name.endsWith(suffix) && it.isFile }
        files(".tsv").forEachIndexed { i,file -> convert(file,i) }
        if (files(".schema.yaml").isEmpty()) {
            for (file in files(".dict.yaml")) {
                val id = file.name.removeSuffix(".dict.yaml")
                table(id,id)
            }
        }
        val schemas = files(".schema.yaml")
        require(schemas.size in 1..32) { "请将方案和词典放在 ZIP 根目录，最多 32 个方案" }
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
        val result = schemas.associate { file ->
            val id = file.name.removeSuffix(".schema.yaml")
            val yaml = file.readText()
            fun field(key: String) = Regex("(?m)^ +$key:[ \\t]*([^#\\r\\n]+)").find(yaml)
                ?.groupValues?.get(1)?.trim()?.trim('"','\'')
            require(idPattern.matches(id) && field("schema_id")==id) { "schema_id 应与文件名一致 · $id" }
            id to (field("name") ?: id).take(36)
        }
        val defaults = File(dir,"default.yaml")
        if (!defaults.exists()) defaults.writeText("config_version: '1'\nschema_list:\n"+
            result.keys.joinToString("") { "  - schema: $it\n" }+"menu:\n  page_size: 9\n")
        return result
    }

    fun export(output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            dir.walkTopDown().filter { it.isFile && it.extension in listOf("yaml","txt","tsv") }.forEach {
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
