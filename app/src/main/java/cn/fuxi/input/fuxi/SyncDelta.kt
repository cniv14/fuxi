package cn.fuxi.input.fuxi

internal object SyncDelta {
    fun base(snapshot:String)=snapshot.substringBefore('\n').ifEmpty { "0" }
    fun peer(reply:String):String {
        require(reply.startsWith("1\n") || reply.startsWith("0\n")) { "无效的增量响应，请升级同步服务" }
        return reply.drop(2)
    }

    // Keep the checksum of the entire resulting snapshot. The server verifies
    // it after applying just the changed rows, before advancing the revision.
    fun patch(before:String,reply:String,merged:String):String {
        val known=peer(reply).lineSequence().drop(1).toHashSet()
        if(reply.startsWith("1\n")) {
            if(reply=="1\n" && merged==before) return ""
            val prior=before.lineSequence().drop(1)
            if(reply=="1\n") known.addAll(prior)
            else {
                fun key(line:String):String {
                    var end=-1
                    repeat(3) {
                        end=line.indexOf('\t',end+1)
                        if(end<0) return line
                    }
                    return line.substring(0,end)
                }
                val replaced=known.mapTo(HashSet(),::key)
                known.addAll(prior.filter { key(it) !in replaced })
            }
        }
        val changed=StringBuilder()
        for(line in merged.lineSequence().drop(1)) {
            if(line.isNotEmpty() && line !in known) changed.append(line).append('\n')
        }
        return if(changed.isEmpty()) "" else base(merged)+"\n"+changed
    }
}

// A separate monitor keeps lifecycle callbacks off the database and SAF lock.
internal class FolderSyncGate {
    private var running=false
    private var lastPath=""
    private var lastStart=0L
    @Synchronized fun claim(path:String,now:Long):Boolean {
        if(running || path.isEmpty() || (path==lastPath && now-lastStart in 0L until 60000L)) return false
        running=true
        lastPath=path
        lastStart=now
        return true
    }
    @Synchronized fun finish() { running=false }
}
