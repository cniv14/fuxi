package cn.fuxi.input.fuxi

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** A single worker coalesces lifecycle events without cancelling an in-flight merge.
 * Only the newest clipboard value is pending; never replay a backlog on reconnect. */
internal object LiveSync {
    private val worker=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val events=Channel<Context>(Channel.CONFLATED)
    private var pending:String?=null
    private var owner=""
    private var generation=0L
    private var retry:Job?=null
    @Volatile var allowReceive=true
    @Volatile var onClip:(()->Unit)?=null

    @Synchronized fun reset() {
        retry?.cancel()
        pending=null
        owner=""
        generation++
    }

    @Synchronized fun trigger(context:Context,text:String?=null) {
        val app=context.applicationContext
        val sync=PrivateSync(app)
        if(!sync.enabled || FuxiPrefs(app).flag("private",false)) return
        if(owner!=sync.account) { reset(); owner=sync.account }
        if(text!=null && sync.autoClip) {
            pending=text.takeIf { it.isNotBlank() && it.fitsClipboard() }
            generation++
        }
        events.trySend(app)
    }

    init {
        worker.launch {
            for(app in events) {
                delay(550)
                while(events.tryReceive().isSuccess) {}
                val sync=PrivateSync(app)
                val (user,version,text)=synchronized(this@LiveSync) { Triple(owner,generation,pending) }
                if(user.isEmpty() || user!=sync.account || !sync.enabled || FuxiPrefs(app).flag("private",false)) continue
                var failure:String?=null
                var detail=""
                if(sync.autoClip && allowReceive) try {
                    val value=sync.clip(text,true)
                    synchronized(this@LiveSync) {
                        if(version==generation && sync.autoClip && user==sync.account && allowReceive &&
                            !FuxiPrefs(app).flag("private",false)) {
                            pending=null
                            if(value.isNotEmpty()) {
                                ClipboardStore.get(app).put(listOf(value),origin=sync.receivedOrigin)
                                RecentClip.offer(value,sync.receivedOrigin)
                                worker.launch(Dispatchers.Main) { onClip?.invoke() }
                            }
                        }
                    }
                } catch(e:Exception) { failure=e.message ?: "剪贴板同步失败" }
                if(sync.enabled && sync.autoWords && user==sync.account) try { detail=sync.words(true) }
                catch(e:Exception) { failure=e.message ?: "词库同步失败" }
                synchronized(this@LiveSync) {
                    if(user==sync.account && sync.enabled) {
                        sync.status=failure ?: ("最近同步  "+java.text.DateFormat.getTimeInstance().format(java.util.Date())+"  "+detail)
                        retry?.cancel()
                        if(failure!=null && text!=null && pending!=null)
                            retry=worker.launch { delay(30000); trigger(app) }
                    }
                }
                delay(1400)
            }
        }
    }
}
