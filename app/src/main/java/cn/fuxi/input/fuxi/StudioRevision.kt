package cn.fuxi.input.fuxi

import java.io.File
import java.util.UUID

/** Private, flat cache directories. Only validated revisions may become current. */
internal class StudioRevision(val root:File,val files:Map<String,String>){
    class History(initial:StudioRevision){
        var current=initial
            private set
        private var previous:StudioRevision?=null
        val undoable get()=previous!=null

        fun <T> patch(next:Map<String,String>,share:(File,File)->Unit,validate:(File)->T):T{
            require(next.keys==current.files.keys)
            if(next==current.files)return validate(current.root)
            val stage=File(current.root.parentFile,"theme-"+UUID.randomUUID())
            check(stage.mkdir())
            try{
                val inputs=requireNotNull(current.root.listFiles())
                require(inputs.map { it.name }.containsAll(next.keys))
                for(file in inputs){
                    require(file.isFile && file.canonicalFile==File(current.root.canonicalFile,file.name))
                    val dest=File(stage,file.name)
                    val text=next[file.name]
                    if(text==null)share(file,dest) else {
                        val bytes=text.encodeToByteArray(throwOnInvalidSequence=true)
                        require(bytes.size in 1..32768)
                        dest.writeBytes(bytes)
                    }
                }
                val result=validate(stage)
                val revision=StudioRevision(stage,next.toMap())
                previous?.root?.deleteRecursively()
                previous=current
                current=revision
                return result
            }finally{
                if(current.root!=stage)stage.deleteRecursively()
            }
        }

        fun <T> undo(validate:(File)->T):T{
            val restored=requireNotNull(previous)
            val result=validate(restored.root)
            val discarded=current
            current=restored
            previous=null
            discarded.root.deleteRecursively()
            return result
        }

        fun close(){
            current.root.deleteRecursively()
            previous?.root?.deleteRecursively()
        }
    }
}
