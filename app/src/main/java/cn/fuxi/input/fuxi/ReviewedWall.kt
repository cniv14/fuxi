package cn.fuxi.input.fuxi

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.webkit.*
import android.widget.FrameLayout
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

/** Only complete, reviewed, self-contained documents may run. Never splice pack data into HTML. */
internal object ReviewedWall {
    private val approved=setOf(
        "bd94f1da04437a83e92d96e5565b3d21f9d70e17726b68af4b5f5a7370c88563" // tide.html
    )
    private const val KEY_HASH="daa210bc3732205964cc33d15192278eaac48d5885894abe7251e7c1660ed7b4"
    private const val PANEL_HASH="8b9ec7231c056f14001d6dc164902a311420e1ed817aa90e719570f7558f0650"
    fun document(file:File,keys:Boolean=false,panel:Boolean=false):String {
        require(file.length() in 1L..32768L)
        val bytes=file.readBytes()
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(if(panel)hash==PANEL_HASH else if(keys)hash==KEY_HASH else hash in approved) { "H5 页面未通过内置审核清单，请使用原版示例或原生画布" }
        return Base64.encodeToString(bytes,Base64.NO_WRAP)
    }

}

@android.annotation.TargetApi(29)
internal class OfflineWall(private val host:FrameLayout,private val fallback:View,private val access:PackAccess,
                           private val panel:KeyPage?=null,private val onAtlas:((Boolean)->Unit)?=null) {
    private val grant=if(onAtlas==null)"run" else "keys"
    private var finished=false
    private val presses=VisualPress()
    private val changes=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,changed ->
        if(!access.allows(host.context,grant))close()
        else if(access.affectsOverlay(changed)){
            if(!interactionAllowed())presses.reset()
            applyTint()
        }
    }
    private fun applyTint(){
        if(onAtlas!=null)return
        browser?.foreground=access.overlay(host.context)
    }
    private var browser:WebView?=null
    private var ready=false
    private var active=false
    private var visibilitySent=false
    private var composing=false
    private val timeout=Runnable { if(!ready)close() }

    @Suppress("DEPRECATION")
    fun open(document:String){
        if(android.os.Build.VERSION.SDK_INT<30){close();return}
        if(!access.allows(host.context,grant)){close();return}
        PackAccess.store(host.context).registerOnSharedPreferenceChangeListener(changes)
        try {
            val view=object:WebView(host.context){
                override fun dispatchTouchEvent(event:MotionEvent)=false
                override fun onCheckIsTextEditor()=false
                override fun onConfigurationChanged(config:Configuration){
                    super.onConfigurationChanged(config)
                    if(active)send("theme")
                }
            }
            browser=view
            applyTint()
            view.apply {
                isFocusableInTouchMode=false
                isFocusable=false
                descendantFocusability=android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                isClickable=false
                isLongClickable=false
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                importantForContentCapture=View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                isSaveEnabled=false
                alpha=0f
                settings.apply {
                    allowFileAccess=false
                    allowContentAccess=false
                    allowFileAccessFromFileURLs=false
                    allowUniversalAccessFromFileURLs=false
                    blockNetworkLoads=true
                    blockNetworkImage=true
                    loadsImagesAutomatically=false
                    mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode=WebSettings.LOAD_NO_CACHE
                    domStorageEnabled=false
                    databaseEnabled=false
                    setGeolocationEnabled(false)
                    mediaPlaybackRequiresUserGesture=true
                    javaScriptCanOpenWindowsAutomatically=false
                    setSupportMultipleWindows(true) // reject onCreateWindow instead of reusing the current view
                    javaScriptEnabled=true
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(this,false)
                for(name in listOf("searchBoxJavaBridge_","accessibility","accessibilityTraversal"))
                    removeJavascriptInterface(name)
                setDownloadListener { _,_,_,_,_-> }
                webChromeClient=object:WebChromeClient(){
                    override fun onPermissionRequest(request:PermissionRequest){request.deny()}
                    override fun onGeolocationPermissionsShowPrompt(origin:String,callback:GeolocationPermissions.Callback){
                        callback.invoke(origin,false,false)
                    }
                    override fun onCreateWindow(v:WebView,dialog:Boolean,gesture:Boolean,msg:android.os.Message)=false
                    override fun onShowFileChooser(v:WebView,result:ValueCallback<Array<android.net.Uri>>,params:FileChooserParams):Boolean {
                        result.onReceiveValue(null)
                        return true
                    }
                }
                setWebViewRenderProcessClient(object:WebViewRenderProcessClient(){
                    override fun onRenderProcessUnresponsive(v:WebView,renderer:WebViewRenderProcess?){
                        if(browser===v)close()
                    }
                    override fun onRenderProcessResponsive(v:WebView,renderer:WebViewRenderProcess?){}
                })
                webViewClient=object:WebViewClient(){
                    override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest)=true
                    override fun shouldOverrideUrlLoading(v:WebView,url:String)=true
                    override fun shouldInterceptRequest(v:WebView,request:WebResourceRequest)=
                        WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(ByteArray(0)))
                    override fun onRenderProcessGone(v:WebView,detail:RenderProcessGoneDetail):Boolean{
                        if(browser===v)close()
                        return true
                    }
                    override fun onPageFinished(v:WebView,url:String){
                        if(browser!==v || ready)return
                        if(onAtlas!=null){
                            val geometry=panel?.let(PanelGeometry::encode)
                            val command=if(geometry==null)"window.fxAtlas" else "window.fxPanel($geometry)"
                            v.evaluateJavascript(command){ raw ->
                                if(browser===v && !finished){
                                    val encoded=runCatching { org.json.JSONArray("["+raw+"]").getString(0) }.getOrNull()
                                    val ok=encoded!=null && access.saveAtlas(host.context,encoded,geometry)
                                    finished=true
                                    close()
                                    onAtlas.invoke(ok)
                                }
                            }
                            return
                        }
                        v.evaluateJavascript("window.fxReady===true"){ result ->
                            if(browser!==v)return@evaluateJavascript
                            if(result!="true"){close();return@evaluateJavascript}
                            ready=true
                            host.removeCallbacks(timeout)
                            fallback.visibility=View.GONE
                            v.alpha=1f
                            visible(host.windowVisibility==View.VISIBLE && host.isShown)
                        }
                    }
                }
            }
            host.addView(view,FrameLayout.LayoutParams(-1,-1))
            host.postDelayed(timeout,3500)
            // An opaque data: origin has no cookie jar or origin storage. No base URL.
            view.loadData(document,"text/html","base64")
        } catch(_:Exception){ close() }
    }

    private fun interactionAllowed()=access.allows(host.context,"interaction") && !access.allows(host.context,"network")
    private fun send(type:String){
        if(!ready || !access.allows(host.context,"run"))return
        if(type!="show" && type!="hide" && type!="theme" && !interactionAllowed())return
        val event=JSONObject().put("type",type)
        if(type=="compose")event.put("active",composing)
        if(type=="theme")event.put("dark",host.context.systemNight)
        browser?.evaluateJavascript("window.dispatchEvent(new CustomEvent('fx',{detail:$event}))",null)
    }
    fun visible(show:Boolean){
        if(!ready || (visibilitySent && active==show))return
        visibilitySent=true
        active=show
        if(show){
            browser?.onResume()
            send("show");send("theme");send("compose")
        } else {
            presses.reset()
            send("hide")
            browser?.onPause()
        }
    }
    fun composition(value:Boolean){
        composing=value
        if(active)send("compose")
    }
    fun press(down:Boolean){
        if(!active || !interactionAllowed()){
            presses.reset()
            return
        }
        if(presses.accept(down,SystemClock.uptimeMillis()))send(if(down)"press" else "release")
    }
    fun close(){
        PackAccess.store(host.context).unregisterOnSharedPreferenceChangeListener(changes)
        host.removeCallbacks(timeout)
        presses.reset()
        ready=false
        visibilitySent=false
        active=false
        val old=browser
        browser=null
        if(old!=null){
            host.removeView(old)
            runCatching { old.destroy() }
        }
        fallback.visibility=View.VISIBLE
        fallback.invalidate()
        if(onAtlas!=null && !finished){
            finished=true
            onAtlas.invoke(false)
        }
    }
}
