package cn.fuxi.input.fuxi

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory

fun main(){
    val root=createTempDirectory("fx-metadata").toFile()
    try {
        val source=File(root,"source").apply { mkdir() }
        val zip=File(root,"full.zip")
        val limit=16*1024*1024
        fun make(name:String,size:Int){
            val file=File(source,name)
            file.bufferedWriter().use { out ->
                out.write("{")
                val spaces=" ".repeat(4096)
                repeat((size-2)/4096){ out.write(spaces) }
                out.write(spaces.take((size-2)%4096))
                out.write("}")
            }
        }
        BackupArchive.records.forEach { make(it,2) }
        make("settings",limit)
        make("profile",limit+1)
        BackupArchive.pack(source,source,zip)
        val stage=File(root,"stage")
        BackupArchive.unpack(zip,stage)
        check(File(stage,"settings").length()==limit.toLong())
        check(File(stage,"profile").length()==limit+1L)
        for(name in listOf("settings","presets")){
            make(name,limit+1)
            ZipOutputStream(zip.outputStream()).use { out ->
                for(key in BackupArchive.records){
                    out.putNextEntry(ZipEntry(key))
                    File(source,key).inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            val dest=File(root,"oversize-$name")
            val rejected=runCatching { BackupArchive.unpack(zip,dest) }.exceptionOrNull()
            check(rejected is IllegalArgumentException && !File(dest,name).exists()) { "accepted oversized $name" }
            val target=File(root,"existing").apply { writeText("original") }
            check(runCatching { BackupArchive.pack(source,source,target) }.exceptionOrNull() is IllegalArgumentException)
            check(target.readText()=="original")
            make(name,2)
        }
        println("Full backup metadata bounds and streamed profile OK")
    } finally { root.deleteRecursively() }
}
