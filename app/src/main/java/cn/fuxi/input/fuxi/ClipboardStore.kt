package cn.fuxi.input.fuxi

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.widget.Toast
import kotlinx.coroutines.*

/** Keep large histories out of preference XML and off the input thread. */
internal class ClipboardStore private constructor(private val app:Context):
    SQLiteOpenHelper(app,"clipboard.db",null,2) {
    companion object {
        const val PAGE=50
        @Volatile private var instance:ClipboardStore?=null
        fun get(context:Context)=instance ?: synchronized(this) {
            instance ?: ClipboardStore(context.applicationContext).also { instance=it }
        }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(1))
    private val old by lazy { app.getSharedPreferences("fuxi_history",Context.MODE_PRIVATE) }
    private val settings by lazy { app.getSharedPreferences("fuxi",Context.MODE_PRIVATE) }
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE clips(id INTEGER PRIMARY KEY, value TEXT NOT NULL UNIQUE, pin INTEGER DEFAULT 0)")
        db.execSQL("CREATE INDEX clips_order ON clips(pin DESC,id DESC)")
        val json=old.getString("items",null) ?: settings.getString("clip_history","[]")!!
        for(item in ClipHistory.read(json).items.asReversed())
            db.execSQL("INSERT OR IGNORE INTO clips(value,pin) VALUES(?,?)",arrayOf<Any>(item.text,if(item.pinned) 1 else 0))
        onUpgrade(db,1,2)
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        db.execSQL("CREATE TABLE origins(ref INTEGER PRIMARY KEY, device TEXT, stamp INTEGER, kind INTEGER)")
        db.execSQL("CREATE TRIGGER clean_origin AFTER DELETE ON clips BEGIN DELETE FROM origins WHERE ref=OLD.id; END")
        db.rawQuery("SELECT id,value FROM clips",null).use { rows ->
            while(rows.moveToNext()) db.execSQL("INSERT INTO origins VALUES(?, '',0,?)",
                arrayOf<Any>(rows.getLong(0),ClipKinds.kind(rows.getString(1))))
        }
    }
    private fun runDb(task:(SQLiteDatabase)->Unit) {
        scope.launch {
            try {
                val db=writableDatabase
                // SQLiteOpenHelper has committed onCreate before preferences are cleared.
                if(old.contains("items")) old.edit().remove("items").apply()
                if(settings.contains("clip_history")) settings.edit().remove("clip_history").apply()
                task(db)
            } catch(e:android.database.SQLException) {
                withContext(Dispatchers.Main) { Toast.makeText(app,"剪贴板读写失败，请检查存储空间",Toast.LENGTH_SHORT).show() }
            }
        }
    }
    private fun trim(db:SQLiteDatabase,limit:Int) {
        db.execSQL("DELETE FROM clips WHERE id IN (SELECT id FROM clips ORDER BY pin DESC,id DESC LIMIT -1 OFFSET ?)",
            arrayOf(limit.coerceIn(1,9999)))
    }
    // Mutations run in FIFO order. Only the first row crosses the process boundary.
    // An incoming copy may be superseded while the database write is pending.
    private fun mutate(incoming:List<String>?=null,task:(SQLiteDatabase)->Unit)=runDb { db ->
        task(db)
        ExternalData.schedule(app)
        val top=db.rawQuery("SELECT value FROM clips ORDER BY pin DESC,id DESC LIMIT 1",null).use {
            if(it.moveToFirst()) it.getString(0) else null
        }
        scope.launch(Dispatchers.Main) {
            val manager=app.getSystemService(ClipboardManager::class.java)
            try {
                val current=manager.primaryClip
                // Pin changes and remote sync have no incoming snapshot to compare.
                // Leave sensitive system clips untouched even for these updates.
                if(current?.markedSensitive()==true) return@launch
                val ours=current?.description?.label?.toString()==MIRROR_LABEL
                val text=current?.takeIf { it.itemCount==1 }?.getItemAt(0)?.text?.toString()
                val stale=incoming!=null && !ours && current.textItems()!=incoming
                when(clipUpdate(top,ours,text,stale)) {
                    ClipUpdate.Keep -> Unit
                    ClipUpdate.Publish -> manager.setPrimaryClip(ClipData.newPlainText(MIRROR_LABEL,top!!))
                    ClipUpdate.Clear -> if(Build.VERSION.SDK_INT>=28) manager.clearPrimaryClip()
                        else manager.setPrimaryClip(ClipData.newPlainText(MIRROR_LABEL,""))
                }
            } catch(_:SecurityException) {
                Toast.makeText(app,"系统未允许更新剪贴板，历史已保存在伏羲",Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun refreshMirror()=mutate { }
    fun limit(n:Int)=mutate { trim(it,n) }
    fun clearUnpinned()=mutate { it.delete("clips","pin=0",null) }
    fun clear()=mutate { it.delete("clips",null,null) }
    fun delete(text:String)=mutate { it.delete("clips","value=?",arrayOf(text)) }
    fun put(values:List<String>,pin:Boolean?=null,fromSystem:Boolean=false,origin:ClipOrigin=ClipOrigin(Build.MODEL,System.currentTimeMillis())) {
        if(values.none { it.isNotBlank() && it.fitsClipboard() }) return
        mutate(if(fromSystem) values else null) { db ->
            val max=settings.getInt("clip_limit",30).coerceIn(1,9999)
            db.beginTransaction()
            try {
                if(pin==true && DatabaseUtils.longForQuery(db,"SELECT count(*) FROM clips WHERE pin=1",null)>=max) {
                    scope.launch(Dispatchers.Main) { Toast.makeText(app,"置顶已满，请先取消一条置顶",Toast.LENGTH_SHORT).show() }
                    return@mutate
                }
                for(text in values.filter { it.isNotBlank() && it.fitsClipboard() }.distinct().take(max).asReversed()) {
                    val old=db.rawQuery("SELECT pin,device,stamp FROM clips LEFT JOIN origins ON ref=id WHERE value=?",arrayOf(text)).use {
                        if(it.moveToFirst()) ClipEntry(text,it.getInt(0)!=0,it.getString(1).orEmpty(),it.getLong(2)) else null
                    }
                    val source=if(pin!=null && old!=null) ClipOrigin(old.device,old.at) else origin
                    if(pin!=null || old?.pinned!=true) {
                        db.delete("clips","value=?",arrayOf(text))
                        db.execSQL("INSERT INTO clips(value,pin) VALUES(?,?)",arrayOf<Any>(text,if(pin==true) 1 else 0))
                    }
                    db.execSQL("INSERT OR REPLACE INTO origins SELECT id,?,?,? FROM clips WHERE value=?",
                        arrayOf<Any>(source.device,source.at,ClipKinds.kind(text),text))
                }
                trim(db,max)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    fun read(requested:Int,pinnedOnly:Boolean,query:String="",kind:Int=0,deliver:(Int,Int,List<ClipEntry>)->Unit)=runDb { db ->
        val args=mutableListOf<String>()
        var filter=" LEFT JOIN origins ON ref=id WHERE 1"
        if(pinnedOnly) filter+=" AND pin=1"
        if(kind!=0) { filter+=" AND kind=?"; args.add(kind.toString()) }
        if(query.isNotBlank()) {
            filter+=" AND (instr(lower(value),lower(?))>0 OR instr(lower(device),lower(?))>0)"
            args.add(query); args.add(query)
        }
        val count=DatabaseUtils.longForQuery(db,"SELECT count(*) FROM clips$filter",args.toTypedArray()).toInt()
        val page=requested.coerceIn(0,(count-1).coerceAtLeast(0)/PAGE)
        val items=buildList {
            db.rawQuery("SELECT value,pin,device,stamp FROM clips$filter ORDER BY pin DESC,id DESC LIMIT $PAGE OFFSET ${page*PAGE}",args.toTypedArray()).use {
                while(it.moveToNext()) add(ClipEntry(it.getString(0),it.getInt(1)!=0,it.getString(2).orEmpty(),it.getLong(3)))
            }
        }
        scope.launch(Dispatchers.Main) { deliver(page,count,items) }
    }
}
