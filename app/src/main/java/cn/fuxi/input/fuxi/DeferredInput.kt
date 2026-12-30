package cn.fuxi.input.fuxi

/** Main-thread input queue. A key can itself emit several native commands. */
internal class DeferredInput {
    private val pending=ArrayDeque<()->Unit>()
    private val continuations=ArrayDeque<()->Unit>()
    private var dispatching=false

    // An action being replayed must not see later physical keys ahead of itself.
    private val current get()=if(dispatching) continuations else pending
    fun isNotEmpty()=current.isNotEmpty()
    fun add(task:()->Unit){ current.addLast(task) }
    fun addFirst(task:()->Unit){ current.addFirst(task) }
    fun clear(){
        pending.clear()
        continuations.clear()
    }

    /** Local decoding can combine subsequent letters; keep its batch semantics. */
    fun takeBatch()=current.toList().also { current.clear() }

    fun resumeNative(busy:()->Boolean){
        if(dispatching)return
        while(pending.isNotEmpty() && !busy()){
            val task=pending.removeFirst()
            dispatching=true
            try {
                task()
            } finally {
                dispatching=false
                // Releases and post-commit actions precede the next physical key.
                while(continuations.isNotEmpty())pending.addFirst(continuations.removeLast())
            }
        }
    }
}
