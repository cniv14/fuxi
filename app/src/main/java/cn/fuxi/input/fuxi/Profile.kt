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
    val parts: List<Segment>, val candidates: List<Segment>, val edits: Int,val prior:List<Segment>,val englishCase:Int,val englishEntry:Boolean=false) {
    val text get() = parts.joinToString("") { it.text }
}

internal class Profile private constructor(context: Context) : SQLiteOpenHelper(context,"local.db",null,4) {
    companion object {
        @Volatile private var instance: Profile? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: Profile(context.applicationContext).also { instance=it }
        }
    }
    val io = Dispatchers.IO.limitedParallelism(1)
    private val writer = CoroutineScope(io+SupervisorJob())
    private fun createPriorities(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS priorities(scheme TEXT,code TEXT,word TEXT,level INTEGER,PRIMARY KEY(scheme,code,word))")
    }
    @Volatile private var cached:Priorities?=null
    internal fun invalidatePriorities() { cached=null }
    @Synchronized fun priorities():Priorities {
        cached?.let { return it }
        return Priorities(rows("SELECT word,code,scheme,level FROM priorities").associate {
            Segment(it[0],it[1],it[2]) to it[3].toInt()
        }).also { cached=it }
    }
    @Synchronized fun resetPriorities() {
        writableDatabase.delete("priorities",null,null)
        cached=null
    }
    @Synchronized fun adjust(word:Segment,action:WordAction) {
        val args=arrayOf(word.scheme,word.code,word.text)
        val db=writableDatabase
        db.beginTransaction()
        try {
            val where="scheme=? AND code=? AND word=?"
            val old=rows("SELECT level FROM priorities WHERE $where",*args).firstOrNull()?.first()?.toInt() ?: 0
            val level=nextPriority(old,action)
            if(action==WordAction.Forget) db.delete("words",where,args)
            if(action==WordAction.Pin) db.execSQL("UPDATE priorities SET level=9 WHERE scheme=? AND code=? AND level=100",arrayOf(word.scheme,word.code))
            if(level==0) db.delete("priorities",where,args)
            else db.execSQL("INSERT OR REPLACE INTO priorities VALUES(?,?,?,?)",arrayOf<Any>(*args,level))
            db.setTransactionSuccessful()
        } finally { db.endTransaction(); cached=null }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createPriorities(db)
        db.execSQL("CREATE TABLE words(mode TEXT,code TEXT,word TEXT,scheme TEXT,custom INTEGER,n INTEGER,PRIMARY KEY(mode,code,word))")
        db.execSQL("CREATE TABLE hours(hour TEXT PRIMARY KEY,chars INTEGER,codes INTEGER,commits INTEGER,ms INTEGER,timed INTEGER,edits INTEGER)")
        db.execSQL("CREATE TABLE ranks(day TEXT,kind TEXT,label TEXT,n INTEGER,PRIMARY KEY(day,kind,label))")
        db.execSQL("CREATE TABLE samples(kind TEXT,line TEXT)")
        createSampleLimits(db)
    }

    // SQLite indexes equal kinds by rowid. At capacity only the oldest entry
    // is removed per insert, without scanning the entire log on each keystroke.
    private fun createSampleLimits(db:SQLiteDatabase) {
        db.execSQL("CREATE INDEX samples_kind ON samples(kind)")
        db.execSQL("CREATE TABLE sample_limits(kind TEXT PRIMARY KEY,cap INTEGER NOT NULL,n INTEGER NOT NULL)")
        db.execSQL("INSERT INTO sample_limits VALUES('typing',50000,0),('trials',0,0),('sentences',0,0)")
        db.execSQL("UPDATE sample_limits SET n=(SELECT count(*) FROM samples WHERE kind=sample_limits.kind)")
        db.execSQL("""CREATE TRIGGER samples_deleted AFTER DELETE ON samples BEGIN
            UPDATE sample_limits SET n=n-1 WHERE kind=OLD.kind;
        END""")
        db.execSQL("""CREATE TRIGGER samples_added AFTER INSERT ON samples BEGIN
            UPDATE sample_limits SET n=n+1 WHERE kind=NEW.kind;
            DELETE FROM samples WHERE rowid=CASE
                WHEN (SELECT cap>0 AND n>cap FROM sample_limits WHERE kind=NEW.kind)
                THEN (SELECT min(rowid) FROM samples WHERE kind=NEW.kind)
            END;
        END""")
    }

    fun setSampleLimit(kind:String,limit:Int) {
        require(kind in listOf("typing","trials","sentences") && limit in 0..1_000_000)
        val db=writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE sample_limits SET cap=? WHERE kind=?",arrayOf<Any>(limit,kind))
            if(limit>0) db.execSQL("DELETE FROM samples WHERE kind=? AND rowid<=(SELECT rowid FROM samples WHERE kind=? ORDER BY rowid DESC LIMIT 1 OFFSET ?)",
                arrayOf<Any>(kind,kind,limit))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    override fun onOpen(db:SQLiteDatabase) {
        super.onOpen(db)
        db.beginTransaction()
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS sample_sizes(kind TEXT PRIMARY KEY,bytes INTEGER NOT NULL,mib INTEGER NOT NULL)")
            db.execSQL("""INSERT OR IGNORE INTO sample_sizes
                SELECT kind,coalesce((SELECT sum(length(CAST(line AS BLOB))+1) FROM samples WHERE kind=l.kind),0),16
                FROM sample_limits l WHERE NOT EXISTS(SELECT 1 FROM sample_sizes WHERE kind=l.kind)""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS size_deleted AFTER DELETE ON samples BEGIN
                UPDATE sample_sizes SET bytes=bytes-length(CAST(OLD.line AS BLOB))-1 WHERE kind=OLD.kind;
            END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS size_added AFTER INSERT ON samples BEGIN
                UPDATE sample_sizes SET bytes=bytes+length(CAST(NEW.line AS BLOB))+1 WHERE kind=NEW.kind;
            END""")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // Account for UTF-8 plus the JSONL newline. Only scan old rows at the limit.
    private fun trimLog(db:SQLiteDatabase,kind:String) {
        val excess=android.database.DatabaseUtils.longForQuery(db,
            "SELECT CASE WHEN mib>0 AND bytes>mib*1048576 THEN bytes-mib*943718 ELSE 0 END FROM sample_sizes WHERE kind=?",arrayOf(kind))
        if(excess<=0) return
        var removed=0L
        var last=0L
        db.rawQuery("SELECT rowid,length(CAST(line AS BLOB))+1 FROM samples WHERE kind=? ORDER BY rowid",arrayOf(kind)).use {
            while(removed<excess && it.moveToNext()) {
                last=it.getLong(0)
                removed+=it.getLong(1)
            }
        }
        db.delete("samples","kind=? AND rowid<=?",arrayOf(kind,last.toString()))
    }

    fun retention(kind:String,mib:Int) {
        require(mib in 0..1024)
        val db=writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE sample_sizes SET mib=? WHERE kind=?",arrayOf<Any>(mib,kind))
            if(mib==0) db.execSQL("UPDATE sample_limits SET cap=0 WHERE kind=?",arrayOf(kind))
            trimLog(db,kind)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun clearLogs() {
        writableDatabase.delete("samples",null,null)
        writableDatabase.execSQL("VACUUM")
    }

    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        createPriorities(db)
        if(oldVersion<4) createSampleLimits(db)
        if(oldVersion>=2) return
        // v1 stored "phrase" for a whole commit, losing its sources. Only recover
        // a source when it is certain. Unknown rows stay inspectable, never ranked.
        db.execSQL("ALTER TABLE words RENAME TO old_words")
        db.execSQL("CREATE TABLE words(mode TEXT,code TEXT,word TEXT,scheme TEXT,custom INTEGER,n INTEGER,PRIMARY KEY(mode,code,word))")
        db.execSQL("""
            INSERT INTO words
            SELECT bucket,code,word,source,max(flag),sum(n) FROM (
                SELECT code,word,n,source,
                    CASE WHEN source='phrase' THEN 2 ELSE custom END AS flag,
                    CASE WHEN source='phrase' THEN 'legacy:'||mode
                         WHEN source='english' THEN 'english-'||substr(mode,-1)
                         ELSE source END AS bucket
                FROM (
                    SELECT *,CASE WHEN instr(mode,'/')>0 THEN mode
                        WHEN scheme!='phrase' THEN scheme
                        WHEN mode='Wubi' OR mode LIKE 'Mixed1-%' THEN 'wubi86'
                        WHEN mode='Pinyin' OR mode LIKE 'Mixed2-%' THEN 'pinyin'
                        ELSE 'phrase' END AS source FROM old_words
                )
            ) GROUP BY bucket,code,word,source
        """.trimIndent())
        db.execSQL("DROP TABLE old_words")
    }

    fun rows(sql:String, vararg args:String) = readableDatabase.rawQuery(sql,args).use { cursor ->
        buildList { while (cursor.moveToNext()) add(List(cursor.columnCount) { cursor.getString(it) ?: "" }) }
    }
    fun searchPreferences(encoders:List<String>,code:String):Array<String>{
        if(encoders.isEmpty() || code.length !in 2..48)return emptyArray()
        // Bounded IN lists use the (mode,code,word) key. Include internal spans,
        // not just the segment boundaries of the first dictionary hypothesis.
        val spans=linkedSetOf(code)
        for(i in code.indices)for(j in i+1..minOf(code.length,i+16))spans+=code.substring(i,j)
        val modes=encoders.distinct()
        val allowed=modes.map{it.substringBefore('-')}.toSet()
        fun marks(n:Int)=List(n){"?"}.joinToString(",")
        return rows("SELECT scheme,code,word,n,custom FROM words WHERE mode IN ("+marks(modes.size)+
            ") AND code IN ("+marks(spans.size)+") AND custom!=2 AND n>0 ORDER BY n DESC,code,word LIMIT 120",
            *(modes+spans).toTypedArray()).filter { it[0] in allowed && it[1] in spans &&
                it[2].length in 1..32 && it[2].all{c->c in '一'..'鿿' || c in 'A'..'Z' || c in 'a'..'z'} }
            .map { it.joinToString(" ") }.toTypedArray()
    }
    fun rank(encoders:List<String>,code:String,choices:Choices):Choices {
        val spans=phraseSpans(choices.sentence)
        val codes=(listOf(code)+spans.map { it.segment.code }).distinct()
        fun placeholders(items:List<String>)=items.joinToString(",") { "?" }
        val learned=rows("SELECT word,code,scheme,n,custom FROM words WHERE mode IN (${placeholders(encoders)}) "+
            "AND code IN (${placeholders(codes)}) AND custom!=2 ORDER BY n DESC LIMIT 120",
            *(encoders+codes).toTypedArray()).map { Learned(Segment(it[0],it[1],it[2]),it[3].toInt(),it[4]=="1") }
        return personalize(code,choices,learned,spans)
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
                    if(learn && r.parts.isNotEmpty()) {
                        fun add(s:Segment,custom:Int) {
                            if(s.scheme=="natural" && s.code.length%2!=0) return
                            val bucket=if(s.scheme=="english") "english-"+r.englishCase else s.scheme
                            db.execSQL("INSERT OR IGNORE INTO words VALUES(?,?,?,?,?,0)",
                                arrayOf<Any>(bucket,s.code,s.text,s.scheme,custom))
                            db.execSQL("UPDATE words SET n=n+1,custom=max(custom,?) WHERE mode=? AND code=? AND word=?",
                                arrayOf<Any>(custom,bucket,s.code,s.text))
                        }
                        r.parts.filter { it.scheme !in setOf("raw","literal","bundle","path","whole","cloud") }.forEach { add(it,if(r.englishEntry && it.scheme=="english" && it.text.length>1) 1 else 0) }
                        phraseSpans(r.prior+r.parts,r.prior.size).forEach { add(it.segment,1) }
                    }
                    if (text.isNotEmpty() && (trials || sentences) && r.parts.none { it.scheme=="raw" }) {
                        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US).format(Date(r.time))
                        val obj = JSONObject().put("created_at",stamp).put("context","").put("input",r.code)
                            .put("scheme",r.mode).put("committed",text)
                        if(sentences) db.execSQL("INSERT INTO samples VALUES('sentences',?)",arrayOf(obj.toString()))
                        if(sentences) trimLog(db,"sentences")
                        if(trials) {
                            val list = JSONArray()
                            r.candidates.forEach { list.put(JSONObject().put("text",it.text).put("code",it.code).put("scheme",it.scheme)) }
                            obj.put("candidates",list).put("chosen",r.candidates.indexOf(r.parts.last()))
                            db.execSQL("INSERT INTO samples VALUES('trials',?)",arrayOf(obj.toString()))
                            trimLog(db,"trials")
                        }
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            } catch (_:android.database.SQLException) { /* Typing must survive low storage. */ }
        }
    }

    fun countKeys(counts:Map<KeyUsage,Int>) {
        val time=System.currentTimeMillis()
        writer.launch {
            try {
                val db=writableDatabase
                val day=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date(time))
                db.beginTransaction()
                try {
                    for((key,n) in counts) {
                        val args=arrayOf(day,key.kind,key.slot)
                        db.execSQL("INSERT OR IGNORE INTO ranks VALUES(?,?,?,0)",args)
                        db.execSQL("UPDATE ranks SET n=n+? WHERE day=? AND kind=? AND label=?",arrayOf(n,*args))
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            } catch (_:android.database.SQLException) { /* Do not interrupt input. */ }
        }
    }

    fun log(entry:TypingEntry) {
        writer.launch {
            try {
                val db=writableDatabase
                db.beginTransaction()
                try {
                    db.execSQL("INSERT INTO samples VALUES('typing',?)",arrayOf(entry.line()))
                    trimLog(db,"typing")
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            } catch (_:android.database.SQLException) { /* Continue typing if storage is full. */ }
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
