package cn.fuxi.input.fuxi

import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.*

internal class BackupData(private val app:Context) {
    private val profile=Profile.get(app)
    private val db get()=profile.writableDatabase
    private val clips get()=ClipboardStore.get(app).writableDatabase
    private val prefs=FuxiPrefs(app).store
    private val presets=app.getSharedPreferences("keyboard_presets",Context.MODE_PRIVATE)
    private val local=setOf("cloud_key","cloud_url","cloud_on","cloud_model","sync_tree","sync_status","guide_v4")
    private val tables=listOf("words","hours","ranks","priorities","sample_limits","samples","fx_device","fx_snapshot")

    private fun prepare() {
        db.execSQL("CREATE TABLE IF NOT EXISTS fx_snapshot(seq INTEGER PRIMARY KEY,data BLOB)")
        db.execSQL("CREATE TABLE IF NOT EXISTS fx_device(id TEXT PRIMARY KEY)")
    }

    private fun settings(store:SharedPreferences):JSONObject=JSONObject().apply {
        for((k,v) in store.all) {
            if(store===prefs && k in local) continue
            put(k,if(v is Set<*>) JSONArray(v) else v)
        }
    }
    private fun apply(store:SharedPreferences,json:JSONObject) {
        val edit=store.edit()
        for(k in store.all.keys) if(store!==prefs || k !in local) edit.remove(k)
        for(k in json.keys()) {
            if(store===prefs && k in local) continue
            when(val v=json.get(k)) {
                is String -> edit.putString(k,v)
                is Boolean -> edit.putBoolean(k,v)
                is Int -> edit.putInt(k,v)
                is Long -> edit.putLong(k,v)
                is JSONArray -> edit.putStringSet(k,(0 until v.length()).map { v.getString(it) }.toSet())
                else -> error("未知配置类型")
            }
        }
        check(edit.commit()) { "保存设置失败" }
    }

    private fun dump(db:SQLiteDatabase,names:List<String>,file:File) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            db.beginTransactionNonExclusive()
            try {
                for(name in names) {
                    out.writeUTF(name)
                    db.rawQuery("SELECT * FROM $name ORDER BY rowid",null).use { row ->
                        out.writeInt(row.columnCount)
                        while(row.moveToNext()) {
                            out.writeBoolean(true)
                            for(i in 0 until row.columnCount) {
                                val type=row.getType(i)
                                out.writeByte(type)
                                when(type) {
                                    Cursor.FIELD_TYPE_NULL -> Unit
                                    Cursor.FIELD_TYPE_INTEGER -> out.writeLong(row.getLong(i))
                                    else -> {
                                        val bytes=if(type==Cursor.FIELD_TYPE_BLOB) row.getBlob(i) else row.getString(i).toByteArray()
                                        out.writeInt(bytes.size); out.write(bytes)
                                    }
                                }
                            }
                        }
                        out.writeBoolean(false)
                    }
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    private fun load(db:SQLiteDatabase,names:List<String>,file:File) {
        DataInputStream(file.inputStream().buffered()).use { input ->
            for(name in names.asReversed()) db.delete(name,null,null)
            for(name in names) {
                require(input.readUTF()==name)
                val n=input.readInt()
                require(n in 1..20)
                val slots=List(n) { "?" }.joinToString(",")
                db.compileStatement("INSERT INTO $name VALUES ($slots)").use { insert ->
                    while(input.readBoolean()) {
                        for(i in 1..n) {
                            when(val type=input.readUnsignedByte()) {
                                Cursor.FIELD_TYPE_NULL -> insert.bindNull(i)
                                Cursor.FIELD_TYPE_INTEGER -> insert.bindLong(i,input.readLong())
                                Cursor.FIELD_TYPE_STRING,Cursor.FIELD_TYPE_BLOB -> {
                                    val size=input.readInt()
                                    require(size in 0..16*1024*1024)
                                    val bytes=ByteArray(size).also { input.readFully(it) }
                                    if(type==Cursor.FIELD_TYPE_BLOB) insert.bindBlob(i,bytes)
                                    else insert.bindString(i,bytes.decodeToString())
                                }
                                else -> error("备份数据类型错误")
                            }
                        }
                        insert.executeInsert()
                    }
                }
                // The insert trigger counts restored samples.
                if(name=="sample_limits") db.execSQL("UPDATE sample_limits SET n=0")
            }
            require(input.read()==-1)
        }
    }

    fun snapshot(stage:File) {
        prepare()
        File(stage,"settings").writeText(settings(prefs).toString())
        File(stage,"presets").writeText(settings(presets).toString())
        dump(db,tables,File(stage,"profile"))
        dump(clips,listOf("clips"),File(stage,"clipboard"))
        BackupArchive.pack(app.filesDir,stage,File(stage,"archive.zip"))
    }

    fun restore(stage:File) {
        val next=JSONObject(File(stage,"settings").readText())
        val layouts=JSONObject(File(stage,"presets").readText())
        val before=settings(prefs)
        val oldLayouts=settings(presets)
        val old=File(stage,"old").apply { check(mkdir()) }
        val moved=mutableListOf<String>()
        prepare()
        NativeRime.run("","","",false)
        FuxiEngine.release()
        db.beginTransaction()
        try {
            clips.beginTransaction()
            try {
                load(db,tables,File(stage,"profile"))
                load(clips,listOf("clips"),File(stage,"clipboard"))
                for(name in BackupArchive.folders) {
                    val root=File(app.filesDir,name)
                    if(root.exists()) check(root.renameTo(File(old,name)))
                    moved.add(name)
                    val restored=File(stage,name)
                    if(restored.exists()) check(restored.renameTo(root))
                }
                apply(presets,layouts)
                apply(prefs,next)
                clips.setTransactionSuccessful()
                db.setTransactionSuccessful()
            } catch(e:Throwable) {
                for(name in moved.asReversed()) {
                    val root=File(app.filesDir,name)
                    if(root.exists()) root.deleteRecursively()
                    val previous=File(old,name)
                    if(previous.exists()) check(previous.renameTo(root))
                }
                apply(presets,oldLayouts)
                apply(prefs,before)
                throw e
            } finally { clips.endTransaction() }
        } finally { db.endTransaction(); profile.invalidatePriorities() }
        ClipboardStore.get(app).refreshMirror()
    }
}
