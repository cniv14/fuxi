package cn.fuxi.input.fuxi

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import org.json.JSONObject

/** Reuse the packaged vocabulary, but let librime compile and query its own
 * dictionary, prism and user database. No parallel translator in this schema. */
internal object NativeTables {
    fun id(scheme:Scheme)="native_"+scheme.name.lowercase()
    @Synchronized fun prepare(home:File,scheme:Scheme,natural:()->String,pinyin:()->ByteBuffer,
                              tables:()->List<java.io.InputStream>):File {
        require(scheme!=Scheme.Mixed)
        val id=id(scheme)
        SchemeUpdate.packages(home) // recover any interrupted staged replacement
        val root=File(home,id)
        if(File(root,"ready.json").isFile) return root
        val source=File(root,"source").apply { mkdirs() }
        File(root,"user").mkdirs()
        val phonetic=scheme==Scheme.Pinyin || scheme==Scheme.Natural
        val alphabet="abcdefghijklmnopqrstuvwxyz"+if(scheme==Scheme.English) "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789" else ""
        val translator=if(phonetic) "script_translator" else "table_translator"
        val algebra=when(scheme) {
            Scheme.Natural -> natural()
            Scheme.Pinyin -> "  algebra:\n    - abbrev/^([a-z]).+$/$1/\n"
            else -> ""
        }
        File(source,"default.yaml").writeText("config_version: '1'\nschema_list:\n  - schema: $id\nmenu:\n  page_size: 7\n")
        File(source,"$id.schema.yaml").writeText("""
            schema:
              schema_id: $id
              name: ${scheme.label}
              version: '1'
            engine:
              processors: [speller, selector, navigator, express_editor]
              segmentors: [abc_segmentor, fallback_segmentor]
              translators: [$translator]
              filters: [uniquifier]
            translator:
              dictionary: $id
              enable_completion: true
              enable_user_dict: true
              enable_sentence: true
            speller:
              alphabet: "$alphabet"
              delimiter: "'"
              auto_select: false
        """.trimIndent()+"\n"+algebra)
        File(source,"$id.dict.yaml").bufferedWriter().use { w ->
            w.write("---\nname: $id\nversion: '1'\nsort: by_weight\n...\n")
            if(phonetic) {
                // FXP1 contains both concatenated and explicit syllable rows.
                // Only the latter and single-character readings belong to script_translator.
                val data=pinyin().order(ByteOrder.LITTLE_ENDIAN)
                val count=data.getInt(4)
                val pool=8+count*12
                val bytes=ByteArray(65536+256)
                for(i in 0 until count) {
                    val at=8+12*i
                    if(data.get(at+9).toInt()!=0) continue
                    val n=data.get(at+8).toInt() and 255
                    val m=data.getShort(at+10).toInt() and 65535
                    data.position(pool+data.getInt(at))
                    data.get(bytes,0,n+m)
                    val code=String(bytes,0,n,Charsets.UTF_8)
                    val syllables=code.count { it=='`' }+1
                    if(syllables==1 && m>4) continue
                    val word=String(bytes,n,m,Charsets.UTF_8)
                    if(syllables==1 && word.codePointCount(0,word.length)!=1) continue
                    // Undo the length bonuses from tools/fuxi/compile_dicts.py.
                    val bonus=.44*syllables-4.8+minOf(.30*(n-syllables+1),3.6)+.90*(syllables-1)+(if(syllables>1) .2 else 0.0)
                    val weight=exp((data.getFloat(at+4)-bonus)/.31).toInt().coerceIn(1,100000000)
                    w.write("$word\t${code.replace('`',' ')}\t$weight\n")
                }
            } else for(input in tables()) input.bufferedReader().useLines { lines ->
                for(line in lines) {
                    val row=line.split('\t')
                    if(row.size<4 || row[0].isBlank() || row[1].isBlank()) continue
                    val weight=exp(row[3].toDouble()+5).toInt().coerceIn(1,10000000)
                    w.write("${row[1]}\t${row[0]}\t$weight\n")
                }
            }
        }
        NativeRime.deploy(root,id)
        File(root,"ready.tmp").apply {
            writeText(JSONObject().put(id,scheme.label).toString())
            check(renameTo(File(root,"ready.json")))
        }
        return root
    }
}

internal fun rimeValues(root:File,id:String):List<String> {
    val built=File(root,"user/build/$id.schema.yaml")
    val values=NativeRime.settings(built.readBytes(),null).decodeToString().lines()
    require(values.size>=6)
    return values
}
