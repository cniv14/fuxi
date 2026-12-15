// SPDX-License-Identifier: LGPL-2.1-or-later
package cn.fuxi.input

import android.content.Intent
import android.os.SystemClock
import android.widget.FrameLayout
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.lifecycle.lifecycleScope
import cn.fuxi.ControlCenter
import cn.fuxi.input.fuxi.*
import kotlinx.coroutines.*

class FuxiInputMethodService : LifecycleInputMethodService() {
    private var board: FuxiKeyboard? = null
    private var unload: Job? = null
    private var floating:FrameLayout?=null
    override fun onCreateCandidatesView():View = FrameLayout(this).also { floating=it }

    fun showSentence(content:View?) {
        val holder=floating ?: return
        if(content==null) {
            if(holder.childCount>0) {
                holder.removeAllViews()
                setCandidatesViewShown(false)
            }
        } else if(content.parent!==holder) {
            (content.parent as? ViewGroup)?.removeView(content)
            holder.removeAllViews()
            holder.addView(content,FrameLayout.LayoutParams(-1,-2))
            setCandidatesViewShown(true)
        }
    }

    override fun onEvaluateFullscreenMode() = false
    override fun onCreateInputView(): View = FuxiKeyboard(this).also { board = it }
    override fun onStartInputView(info: EditorInfo, restarting:Boolean) {
        super.onStartInputView(info,restarting)
        unload?.cancel()
        board?.start(info)
    }
    override fun onFinishInputView(finishingInput:Boolean) {
        board?.finish()
        val wait = FuxiPrefs(this).number("release",60)
        unload?.cancel()
        unload = lifecycleScope.launch {
            delay(wait*1000L)
            withContext(Dispatchers.IO) { FuxiEngine.release() }
        }
        super.onFinishInputView(finishingInput)
    }
    override fun onDestroy() {
        board?.finish()
        super.onDestroy()
        FuxiEngine.release()
    }
    fun settings(page:Int) {
        startActivity(Intent(this,ControlCenter::class.java).putExtra("page",page)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }
    fun commitText(value:String) = currentInputConnection?.commitText(value,1)==true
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
