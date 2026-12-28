package cn.fuxi.input.fuxi

import android.app.Application
import android.content.Context
import cn.fuxi.BuildConfig
import cn.fuxi.R
import java.io.File
import java.io.InputStream

class FuxiApplication:Application(){
    override fun onCreate(){
        super.onCreate()
        BundledData.app=this
        if(!BuildConfig.UPDATE_ONLY && !BundledData.current(this)){
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                runCatching { BundledData.install(this) }
            },"Fuxi resources").start()
        }
    }
}

/** Persistent app-private data, never Android's disposable cache or user-editable schemes. */
internal object BundledData {
    lateinit var app:Application
    fun palettes():List<List<String>> {
        val rows=runCatching { asset(app,"themes/palettes.txt").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { it.split(" ") }.toList()
        } }.getOrNull()
        if(rows!=null && rows.size>=8 && rows.all { it.size==10 })return rows
        return List(8){ "基础 152934 192f3b eff7fa 254955 60e1c7 efc486 72e4ce 9abdff a9bfca".split(" ") }
    }
    private val ids=listOf(R.raw.fuxi_wubi86,R.raw.fuxi_english,R.raw.fuxi_pinyin,R.raw.fuxi_natural,
        R.raw.extra_wubi,R.raw.extra_natural,R.raw.extra_pinyin,R.raw.fuxi_student,R.raw.fuxi_rank,
        R.raw.fuxi_next,R.raw.fuxi_next_large)
    private fun base(c:Context)=File(c.noBackupFilesDir,"fuxi-data-v1")
    private fun root(c:Context):File? {
        val home=base(c)
        val version=File(home,"active").takeIf { it.isFile }?.readText()?.toIntOrNull() ?: return null
        return File(home,version.toString())
    }
    fun current(c:Context):Boolean {
        val dir=root(c) ?: return false
        return (BuildConfig.UPDATE_ONLY || dir.name==BuildConfig.VERSION_CODE.toString()) &&
            ids.all { File(dir,c.resources.getResourceEntryName(it)).length()>8 } &&
            listOf("builtin","rime","native","themes").all { File(dir,it).listFiles()?.isNotEmpty()==true }
    }
    @Synchronized fun install(c:Context){
        check(!BuildConfig.UPDATE_ONLY)
        if(current(c))return
        val home=base(c).apply { mkdirs() }
        val dir=File(home,BuildConfig.VERSION_CODE.toString()).apply { mkdirs() }
        fun copy(name:String,input:InputStream){
            input.use { source ->
                val target=File(dir,name)
                target.parentFile!!.mkdirs()
                val temp=File.createTempFile("data",".part",target.parentFile)
                try {
                    temp.outputStream().use { check(source.copyTo(it,65536)>0) }
                    check(temp.renameTo(target))
                }finally{ temp.delete() }
            }
        }
        ids.forEach { copy(c.resources.getResourceEntryName(it),c.resources.openRawResource(it)) }
        for(folder in listOf("native","builtin","rime","themes")){
            val names=c.assets.list(folder).orEmpty()
            check(names.isNotEmpty())
            for(name in names)copy("$folder/$name",c.assets.open("$folder/$name"))
        }
        val pending=File(home,"pending")
        pending.writeText(dir.name)
        check(pending.renameTo(File(home,"active")))
        home.listFiles()?.filter { it.isDirectory && it.name.toIntOrNull()!=null && it!=dir }?.forEach { it.deleteRecursively() }
    }
    private fun data(c:Context):File {
        if(!BuildConfig.UPDATE_ONLY && !current(c))install(c)
        return requireNotNull(root(c)) { "请先安装并打开 Full 版" }
    }
    fun file(c:Context,id:Int)=File(data(c),c.resources.getResourceEntryName(id))
    fun raw(c:Context,id:Int):InputStream=if(BuildConfig.UPDATE_ONLY)file(c,id).inputStream() else c.resources.openRawResource(id)
    fun asset(c:Context,path:String):InputStream=if(BuildConfig.UPDATE_ONLY)File(data(c),path).inputStream() else c.assets.open(path)
    fun names(c:Context,folder:String)=if(BuildConfig.UPDATE_ONLY)File(data(c),folder).list().orEmpty() else c.assets.list(folder).orEmpty()
}
