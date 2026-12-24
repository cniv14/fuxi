package cn.fuxi.input.fuxi

import android.content.*
import android.graphics.Bitmap
import android.os.*
import android.view.*
import android.widget.*
import java.io.File
import kotlin.math.*

internal class PetShelf(private val anchor:View, private val composing:()->Boolean):ServiceConnection {
    private val context=anchor.context
    private val crop=FrameLayout(context)
    private val popup=PopupWindow(crop,0,0,false).apply {
        inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
        isClippingEnabled=false
        animationStyle=0
    }
    private val location=IntArray(2)
    private var requested=0
    private var lastX=-1
    private var lastY=0
    private val pet=ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_CENTER }
    private var service:Messenger?=null
    private var bound=false
    private var running=false
    private var sent=false
    private var model:File?=null
    private var selected=""
    private var roaming=true
    private var born=0L
    private var greeted=-10000L
    private var generation=0
    private val requestFrame=Runnable {
        if(running&&sent)runCatching { service?.send(Message.obtain(null,6,generation,0)) }
    }
    private val reply=Messenger(Handler(Looper.getMainLooper()){ msg ->
        if(running&&generation==msg.arg1){
            val image=msg.data.getParcelable<Bitmap>("frame")
            if(msg.what==5&&image!=null){
                pet.setImageBitmap(image)
                anchor.postDelayed(requestFrame,52)
            }else fail()
        }
        true
    })
    init{
        crop.addView(pet)
        pet.setOnClickListener { greet() }
        pet.contentDescription="向键盘伙伴打招呼"
    }
    fun begin(p:FuxiPrefs){
        end()
        val file=SkinPack.asset(context,p,"pet_file") ?: return
        if(!p.flag("pet_enable",false))return
        model=file
        selected=p.string("pet_motion")
        roaming=p.flag("pet_roam")
        requested=(p.number("pet_height",56).coerceIn(44,124)*anchor.resources.displayMetrics.density).roundToInt()
        running=true
        born=SystemClock.uptimeMillis()
        anchor.post(start)
    }
    private val start=Runnable { if(anchor.isAttachedToWindow)connect() }
    private fun connect(){
        if(!running||bound)return
        bound=runCatching { context.bindService(Intent(context,PetRenderer::class.java),this,Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if(!bound)fail() else anchor.post(animatePet)
    }
    fun end(){
        running=false
        generation++
        pet.setImageDrawable(null)
        anchor.removeCallbacks(start)
        popup.dismiss()
        anchor.removeCallbacks(requestFrame)
        anchor.removeCallbacks(animatePet)
        if(bound){
            runCatching { service?.send(Message.obtain(null,3)) }
            context.unbindService(this)
        }
        bound=false;service=null;sent=false
    }
    private fun fail(){if(running){end();Toast.makeText(context,"无法显示模型，请检查 MOC3 和贴图",Toast.LENGTH_SHORT).show()}}
    override fun onServiceConnected(name:ComponentName,binder:IBinder){service=Messenger(binder);attach()}
    override fun onServiceDisconnected(name:ComponentName){fail()}
    private fun attach(){
        val ipc=service ?: return
        if(!running||sent)return
        try{
            ParcelFileDescriptor.open(model!!,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                ipc.send(Message.obtain(null,1,generation,0).apply{
                    replyTo=reply
                    data=Bundle().apply { putParcelable("model",fd) }
                })
                sent=true
            }
        }catch(_:Exception){fail()}
    }
    private fun greet(){
        greeted=SystemClock.uptimeMillis()
        runCatching{service?.send(Message.obtain(null,2).apply{data=Bundle().apply{putString("motion",selected.ifEmpty{"@hello"})}})}
    }
    private val animatePet=object:Runnable {
        var cycle=-1
        override fun run(){
            if(!running)return
            val now=SystemClock.uptimeMillis()
            val t=(now-born)/1000f
            val part=t%24f
            val walk=if(roaming) ((part-5)/6).coerceIn(0f,1f)-((part-17)/6).coerceIn(0f,1f) else .5f
            val stride=if(roaming) sin(walk*PI).toFloat() else 0f
            if(part>12&&cycle!=(t/24).toInt()){cycle=(t/24).toInt();greet()}
            val greeting=(now-greeted) in 0..2100
            val hide=if(part in 14f..17f && !greeting)sin((part-14)*PI/3).toFloat() else 0f
            val step=sin(t*12)
            // Only the small clipped window floats above the IME. Never reserve a row.
            anchor.getLocationOnScreen(location)
            val height=minOf(requested,anchor.width/4,location[1]/2,anchor.height/4)
            if(!anchor.isShown || composing() || height<=0 || pet.drawable==null){
                if(popup.isShowing)popup.dismiss()
                anchor.postDelayed(this,80)
                return
            }
            val width=(height*1.15f).roundToInt()
            val x=((anchor.width-width)*(.5f-.43f*cos(walk*PI).toFloat())).roundToInt()
            val y=-anchor.height-height
            val resize=popup.width!=width || popup.height!=height
            if(resize){
                val size=(height*1.46f).roundToInt()
                pet.layoutParams=FrameLayout.LayoutParams(size,size,Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            }
            try {
                if(!popup.isShowing){
                    popup.width=width
                    popup.height=height
                    popup.showAsDropDown(anchor,x,y,Gravity.START)
                }else if(resize || x!=lastX || y!=lastY)popup.update(anchor,x,y,width,height)
                lastX=x
                lastY=y
            }catch(_:WindowManager.BadTokenException){end();return}
            pet.translationY=height*(.16f+.014f*sin(t*2.3f)+.7f*hide+.57f*(1-t/.8f).coerceAtLeast(0f)-
                .14f*stride-.065f*abs(step)*stride-(if(greeting).14f else 0f))
            pet.rotation=if(greeting) sin(t*8)*7 else -7f*(1-stride)+stride*step*4
            pet.scaleY=if(greeting)1f else .89f+.11f*stride
            anchor.postDelayed(this,33)
        }
    }
}
