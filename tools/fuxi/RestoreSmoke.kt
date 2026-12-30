package cn.fuxi.input.fuxi

import java.io.File
import java.io.IOException

fun main(args:Array<String>){
    for(blocked in listOf(false,true)){
        val base=File(args.single(),"rollback-$blocked").apply { check(mkdir()) }
        val files=File(base,"files")
        val stage=File(base,"stage").apply { check(mkdir()) }
        fun put(root:File,name:String,text:String){
            File(root,name).mkdirs()
            File(root,"$name/value").writeText(text)
        }
        for(name in listOf("rime","models")){
            put(files,name,"original")
            put(stage,name,"replacement")
        }
        put(stage,"backgrounds","new")
        put(files,"predictors","legacy")
        val old=BackupArchive.recoveryFolder(stage)
        val moved=mutableListOf<String>()
        val failure=IOException("simulated failure after folder swap")
        try {
            BackupArchive.installFolders(files,stage,old,moved)
            check(File(files,"models/value").readText()=="replacement")
            if(blocked)put(stage,"models","occupied")
            BackupArchive.rollbackFolders(files,stage,old,moved,failure)
        } finally {
            stage.deleteRecursively() // ExternalData.stage
        }
        check(File(files,"rime/value").readText()=="original")
        check(File(files,"predictors/value").readText()=="legacy")
        check(!File(files,"backgrounds").exists())
        check(File(if(blocked)old else files,"models/value").readText()=="original")
        check(old.exists()==blocked && failure.suppressed.size==if(blocked)1 else 0)
        println("Folder rollback OK: blocked=$blocked")
    }

    // A nonempty destination forces the actual rename in installFolders to fail
    // after rime has already been replaced, before models has moved.
    val partial=File(args.single(),"partial")
    val files=File(partial,"files")
    val stage=File(partial,"stage").apply { check(mkdirs()) }
    val old=BackupArchive.recoveryFolder(stage)
    for(folder in listOf("rime","models")){
        for(root in listOf(files,stage)){
            check(File(root,folder).mkdirs())
            File(root,"$folder/value").writeText(root.name)
        }
    }
    check(File(old,"models").mkdir())
    val obstacle=File(old,"models/block").apply { writeText("occupied") }
    val moved=mutableListOf<String>()
    val error=runCatching { BackupArchive.installFolders(files,stage,old,moved) }.exceptionOrNull()
    check(error is IllegalStateException && "rime" in moved && "models" !in moved)
    check(File(files,"rime/value").readText()=="stage")
    check(obstacle.delete() && obstacle.parentFile!!.delete())
    BackupArchive.rollbackFolders(files,stage,old,moved,error)
    stage.deleteRecursively()
    check(!old.exists() && error.suppressed.isEmpty())
    for(folder in listOf("rime","models"))check(File(files,"$folder/value").readText()=="files")
    println("Partial installation rollback OK")
}
