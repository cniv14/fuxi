package cn.fuxi.input.fuxi

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.widget.Toast
import kotlinx.coroutines.*

/** Keep large histories out of preference XML and off the input thread. */
internal class ClipboardStore private constructor(private val app:Context):
    SQLiteOpenHelper(app,"clipboard.db",null,1) {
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
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=Unit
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
    fun limit(n:Int)=runDb { trim(it,n) }
    fun clear()=runDb { it.delete("clips",null,null) }
    fun delete(text:String)=runDb { it.delete("clips","value=?",arrayOf(text)) }
    fun put(values:List<String>,pin:Boolean?=null)=runDb { db ->
        val max=settings.getInt("clip_limit",30).coerceIn(1,9999)
        db.beginTransaction()
        try {
            if(pin==true && DatabaseUtils.longForQuery(db,"SELECT count(*) FROM clips WHERE pin=1",null)>=max) {
                scope.launch(Dispatchers.Main) { Toast.makeText(app,"置顶已满，请先取消一条置顶",Toast.LENGTH_SHORT).show() }
                return@runDb
            }
            for(text in values.filter { it.isNotBlank() && it.length<=4096 }.distinct().take(max).asReversed()) {
                if(pin==null) db.execSQL("INSERT OR REPLACE INTO clips(value,pin) SELECT ?,0 WHERE NOT EXISTS (SELECT 1 FROM clips WHERE value=? AND pin=1)",arrayOf(text,text))
                else db.execSQL("INSERT OR REPLACE INTO clips(value,pin) VALUES(?,?)",arrayOf<Any>(text,if(pin) 1 else 0))
            }
            trim(db,max)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun read(requested:Int,pinnedOnly:Boolean,deliver:(Int,Int,List<ClipEntry>)->Unit)=runDb { db ->
        val filter=if(pinnedOnly) " WHERE pin=1" else ""
        val count=DatabaseUtils.longForQuery(db,"SELECT count(*) FROM clips$filter",null).toInt()
        val page=requested.coerceIn(0,(count-1).coerceAtLeast(0)/PAGE)
        val items=buildList {
            db.rawQuery("SELECT value,pin FROM clips$filter ORDER BY pin DESC,id DESC LIMIT $PAGE OFFSET ${page*PAGE}",null).use {
                while(it.moveToNext()) add(ClipEntry(it.getString(0),it.getInt(1)!=0))
            }
        }
        scope.launch(Dispatchers.Main) { deliver(page,count,items) }
    }
}
