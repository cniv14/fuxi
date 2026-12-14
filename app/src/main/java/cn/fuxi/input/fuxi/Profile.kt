package cn.fuxi.input.fuxi

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal data class Record(val time: Long, val elapsed: Long, val mode: String, val code: String,
    val parts: List<Segment>, val candidates: List<Segment>, val edits: Int) {
    val text get() = parts.joinToString("") { it.text }
}

internal class Profile private constructor(context: Context) : SQLiteOpenHelper(context,"local.db",null,1) {
    companion object {
        @Volatile private var instance: Profile? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: Profile(context.applicationContext).also { instance=it }
        }
    }
    val io = Dispatchers.IO.limitedParallelism(1)
    private val writer = CoroutineScope(io+SupervisorJob())
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE words(mode TEXT,code TEXT,word TEXT,scheme TEXT,custom INTEGER,n INTEGER,PRIMARY KEY(mode,code,word))")
        db.execSQL("CREATE TABLE hours(hour TEXT PRIMARY KEY,chars INTEGER,codes INTEGER,commits INTEGER,ms INTEGER,timed INTEGER,edits INTEGER)")
        db.execSQL("CREATE TABLE ranks(day TEXT,kind TEXT,label TEXT,n INTEGER,PRIMARY KEY(day,kind,label))")
        db.execSQL("CREATE TABLE samples(kind TEXT,line TEXT)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion:Int, newVersion:Int) = Unit

    fun rows(sql:String, vararg args:String) = readableDatabase.rawQuery(sql,args).use { cursor ->
        buildList { while (cursor.moveToNext()) add(List(cursor.columnCount) { cursor.getString(it) ?: "" }) }
    }
    fun rank(mode:String,code:String,choices:Choices): Choices {
        val learned = rows("SELECT word,scheme,n FROM words WHERE mode=? AND code=? ORDER BY n DESC LIMIT 6",mode,code)
        if (learned.isEmpty()) return choices
        val extras = learned.map { Segment(it[0],code,it[1]) }
        val preferred = if (learned.first()[2].toInt()>=2) listOf(extras.first()) else choices.sentence
        return Choices(preferred,(preferred.take(1)+extras+choices.words).distinctBy { it.text to it.code })
    }

    fun record(p:FuxiPrefs, r:Record) {
        val learn = p.flag("learn")
        val stats = p.flag("stats")
        val trials = p.flag("collect_trials",false)
        val sentences = p.flag("collect_sentences",false)
        if (!learn && !stats && !trials && !sentences) return
        writer.launch {
            try {
                val db = writableDatabase
                db.beginTransaction()
                try {
                    val hour = SimpleDateFormat("yyyy-MM-dd HH",Locale.US).format(Date(r.time))
                    val text = r.text
                    if (stats) {
                        val chars = text.codePointCount(0,text.length)
                        val elapsed = r.elapsed
                        db.execSQL("INSERT OR IGNORE INTO hours VALUES(?,0,0,0,0,0,0)",arrayOf(hour))
                        db.execSQL("UPDATE hours SET chars=chars+?,codes=codes+?,commits=commits+?,ms=ms+?,timed=timed+?,edits=edits+? WHERE hour=?",
                            arrayOf(chars,r.code.length,if (chars>0) 1 else 0,elapsed,if (elapsed>0) chars else 0,r.edits,hour))
                        fun bump(kind:String,label:String) {
                            val args = arrayOf(hour.take(10),kind,label)
                            db.execSQL("INSERT OR IGNORE INTO ranks VALUES(?,?,?,0)",args)
                            db.execSQL("UPDATE ranks SET n=n+1 WHERE day=? AND kind=? AND label=?",args)
                        }
                        var i=0
                        while (i<text.length) {
                            val end = text.offsetByCodePoints(i,1)
                            bump("char",text.substring(i,end))
                            i=end
                        }
                        r.parts.forEach {
                            bump("scheme",it.scheme)
                            if(it.text.codePointCount(0,it.text.length)>1) bump("word",it.text)
                        }
                    }
                    if (learn && r.parts.isNotEmpty() && r.parts.none { it.scheme=="raw" }) {
                        fun add(s:Segment, custom:Int) {
                            db.execSQL("INSERT OR IGNORE INTO words VALUES(?,?,?,?,?,0)", arrayOf<Any>(r.mode,s.code,s.text,s.scheme,custom))
                            db.execSQL("UPDATE words SET n=n+1 WHERE mode=? AND code=? AND word=?",arrayOf(r.mode,s.code,s.text))
                        }
                        r.parts.forEach { add(it,0) }
                        if(r.parts.size>1) add(Segment(text,r.code,"phrase"),1)
                    }
                    if (text.isNotEmpty() && (trials || sentences) && r.parts.none { it.scheme=="raw" }) {
                        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US).format(Date(r.time))
                        val obj = JSONObject().put("created_at",stamp).put("context","").put("input",r.code)
                            .put("scheme",r.mode).put("committed",text)
                        if(sentences) db.execSQL("INSERT INTO samples VALUES('sentences',?)",arrayOf(obj.toString()))
                        if(trials) {
                            val list = JSONArray()
                            r.candidates.forEach { list.put(JSONObject().put("text",it.text).put("code",it.code).put("scheme",it.scheme)) }
                            obj.put("candidates",list).put("chosen",r.candidates.indexOf(r.parts.first()))
                            db.execSQL("INSERT INTO samples VALUES('trials',?)",arrayOf(obj.toString()))
                        }
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            } catch (_:android.database.SQLException) { /* Typing must survive low storage. */ }
        }
    }

    fun export(kind:String,out:OutputStream) {
        out.bufferedWriter().use { w ->
            readableDatabase.rawQuery("SELECT line FROM samples WHERE kind=? ORDER BY rowid",arrayOf(kind)).use {
                while(it.moveToNext()) { w.write(it.getString(0)); w.newLine() }
            }
        }
    }
}
