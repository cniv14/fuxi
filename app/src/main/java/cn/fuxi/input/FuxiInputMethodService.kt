// SPDX-License-Identifier: LGPL-2.1-or-later
package cn.fuxi.input

import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.inputmethodservice.InputMethodService
import cn.fuxi.ControlCenter
import cn.fuxi.input.fuxi.*
import kotlinx.coroutines.*

class FuxiInputMethodService : InputMethodService() {
    internal val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var board: FuxiKeyboard? = null
    private var unload: Job? = null
    private val prefs by lazy { FuxiPrefs(this) }
    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    private var syncPoll:Job?=null
    private val clipChanged=ClipboardManager.OnPrimaryClipChangedListener {
        prefs.history.forgetLocal()
        val allowTip=prefs.flag("clip_suggest") && !prefs.flag("private",false)
        if(allowTip || prefs.flag("auto_clips",true) || PrivateSync(this).enabled) {
            val info=currentInputEditorInfo
            val safe=info==null || FuxiKeyboard.clipAllowed(info)
            if(allowTip && (info==null || FuxiKeyboard.clipAllowed(info))) {
                RecentClip.local(clipboard,true)
                board?.clipboardChanged()
            }
            if(prefs.clipboardAvailable(safe) && (prefs.flag("auto_clips",true) || PrivateSync(this).enabled)) {
                val texts=clipboard.incomingTexts()
                if(texts.isEmpty()) return@OnPrimaryClipChangedListener
                if(prefs.flag("auto_clips",true)) {
                    prefs.capture(texts)
                    board?.clipboardChanged()
                }
                if(safe && !prefs.flag("private",false)) {
                    LiveSync.trigger(this,texts.first())
                    ProfileSync.schedule(this)
                }
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        LiveSync.onClip={ board?.clipboardChanged() }
        clipboard.addPrimaryClipChangedListener(clipChanged)
    }
    private var trackedBack=false
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean {
        if(keyCode==KeyEvent.KEYCODE_BACK && isInputViewShown) {
            if(event.repeatCount==0) trackedBack=board?.returnToMain()==true
            if(trackedBack) return true
        }
        if(isInputViewShown && board?.hardware(event)==true) return true
        return super.onKeyDown(keyCode,event)
    }
    override fun onKeyUp(keyCode:Int,event:KeyEvent):Boolean {
        if(keyCode==KeyEvent.KEYCODE_BACK && trackedBack) {
            trackedBack=false
            return true
        }
        if(isInputViewShown && board?.hardware(event)==true) return true
        return super.onKeyUp(keyCode,event)
    }
    override fun onEvaluateFullscreenMode() = false
    override fun onCreateInputView(): View {
        if(cn.fuxi.BuildConfig.UPDATE_ONLY && !cn.fuxi.input.fuxi.BundledData.current(this)){
            return android.widget.TextView(this).apply {
                text="伏羲 Lite 缺少资源，请先安装并打开 Full 版。"
                setPadding(32,56,32,56)
            }
        }
        val keyboard=FuxiKeyboard(this)
        board=keyboard
        return object:android.widget.FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                // The decorative surface follows the keyboard, never the available screen height.
                measureChild(keyboard,widthMeasureSpec,heightMeasureSpec)
                val w=keyboard.measuredWidth
                val h=keyboard.measuredHeight
                keyboard.scene.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY))
                setMeasuredDimension(w,h)
            }
        }.apply {
            addView(keyboard.scene,android.widget.FrameLayout.LayoutParams(-1,-1))
            addView(keyboard,android.widget.FrameLayout.LayoutParams(-1,-2))
        }
    }
    override fun onUpdateSelection(oldSelStart:Int,oldSelEnd:Int,newSelStart:Int,newSelEnd:Int,candidatesStart:Int,candidatesEnd:Int){
        super.onUpdateSelection(oldSelStart,oldSelEnd,newSelStart,newSelEnd,candidatesStart,candidatesEnd)
        if(oldSelStart!=newSelStart || oldSelEnd!=newSelEnd)board?.editorCaretMoved(newSelStart,newSelEnd)
    }
    override fun onStartInput(info:EditorInfo,restarting:Boolean){
        board?.resetEditor()
        super.onStartInput(info,restarting)
    }
    override fun onFinishInput(){
        board?.resetEditor()
        super.onFinishInput()
    }
    override fun onStartInputView(info: EditorInfo, restarting:Boolean) {
        super.onStartInputView(info,restarting)
        unload?.cancel()
        if(FuxiKeyboard.clipAllowed(info) && prefs.flag("clip_suggest") && !prefs.flag("private",false))
            RecentClip.local(clipboard,false)
        board?.start(info)
        syncPoll?.cancel()
        LiveSync.allowReceive=FuxiKeyboard.clipAllowed(info)
        if(LiveSync.allowReceive) {
            ProfileSync.schedule(this)
            LiveSync.trigger(this)
            if(PrivateSync(this).enabled) syncPoll=serviceScope.launch {
                while(isActive) {
                    delay(10000)
                    LiveSync.trigger(this@FuxiInputMethodService)
                }
            }
        }
    }
    override fun onFinishInputView(finishingInput:Boolean) {
        syncPoll?.cancel()
        board?.finish()
        if(LiveSync.allowReceive) {
            LiveSync.trigger(this)
            ProfileSync.schedule(this)
        }
        LiveSync.allowReceive=true
        ExternalData.schedule(this)
        val wait = FuxiPrefs(this).number("release",60)
        unload?.cancel()
        unload = serviceScope.launch {
            delay(wait*1000L)
            withContext(Dispatchers.IO) { FuxiEngine.release() }
        }
        super.onFinishInputView(finishingInput)
    }
    override fun onDestroy() {
        LiveSync.onClip=null
        clipboard.removePrimaryClipChangedListener(clipChanged)
        syncPoll?.cancel()
        board?.finish()
        if(LiveSync.allowReceive) {
            LiveSync.trigger(this)
            ProfileSync.schedule(this)
        }
        LiveSync.allowReceive=true
        serviceScope.cancel()
        super.onDestroy()
        FuxiEngine.release()
    }
    fun settings(page:Int,newPhrase:Boolean=false) {
        startActivity(Intent(this,ControlCenter::class.java).putExtra("page",page).putExtra("new_phrase",newPhrase)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }
    fun commitText(value:String):Boolean {
        if(board?.searchInput(value)==true)return true
        if(currentInputConnection?.commitText(value,1)!=true)return false
        board?.editorCommitted(value)
        return true
    }
    fun handleBackspaceDirectly() = sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    fun handleReturnKey() {
        val info=currentInputEditorInfo ?: return
        val action=info.imeOptions and EditorInfo.IME_MASK_ACTION
        when {
            info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            info.actionLabel!=null -> currentInputConnection?.performEditorAction(info.actionId)
            action>EditorInfo.IME_ACTION_NONE -> currentInputConnection?.performEditorAction(action)
            else -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }
    fun sendCombinationKeyEvents(key:Int,ctrl:Boolean,shift:Boolean) {
        val stamp=SystemClock.uptimeMillis()
        val meta=(if(ctrl) KeyEvent.META_CTRL_ON else 0) or (if(shift) KeyEvent.META_SHIFT_ON else 0)
        for (a in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP))
            currentInputConnection?.sendKeyEvent(KeyEvent(stamp,stamp,a,key,0,meta))
    }
}
