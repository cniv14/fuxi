package cn.fuxi.input.fuxi

import android.content.Context
import android.graphics.*
import android.hardware.*
import android.view.Surface
import android.view.View
import java.util.Calendar
import kotlin.math.*

/** Native backgrounds subscribe only while visible. Samples never leave the process. */
internal class SceneSensors(context:Context):SensorEventListener,AutoCloseable {
    enum class Channel(val id:Int){
        Acceleration(Sensor.TYPE_ACCELEROMETER),MagneticField(Sensor.TYPE_MAGNETIC_FIELD),
        Rotation(Sensor.TYPE_ROTATION_VECTOR),Gyroscope(Sensor.TYPE_GYROSCOPE),
        Gravity(Sensor.TYPE_GRAVITY),LinearAcceleration(Sensor.TYPE_LINEAR_ACCELERATION),
        Light(Sensor.TYPE_LIGHT),Pressure(Sensor.TYPE_PRESSURE),Proximity(Sensor.TYPE_PROXIMITY)
    }
    private val manager=context.getSystemService(SensorManager::class.java)
    private val sinks=mutableMapOf<Int,(FloatArray)->Unit>()
    fun subscribe(channel:Channel,receive:(FloatArray)->Unit):Boolean {
        val sensor=manager?.getDefaultSensor(channel.id) ?: return false
        if(!manager.registerListener(this,sensor,50000))return false
        sinks[channel.id]=receive
        return true
    }
    override fun onSensorChanged(event:SensorEvent){ sinks[event.sensor.type]?.invoke(event.values.clone()) }
    override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int){}
    override fun close(){ manager?.unregisterListener(this);sinks.clear() }
}

internal class InstrumentDial(c:Context,private val compass:Boolean,rate:Int):View(c){
    private var sensors:SceneSensors?=null
    private var heading:Float?=null
    private val matrix=FloatArray(9)
    private val rotated=FloatArray(9)
    private val angles=FloatArray(3)
    private val frame=1000L/rate.coerceIn(12,48)
    private var active=false
    private fun bearing(){
        val axes=when(display?.rotation){
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        if(!SensorManager.remapCoordinateSystem(matrix,axes.first,axes.second,rotated))return
        val degrees=SensorManager.getOrientation(rotated,angles)[0]*180f/PI.toFloat()
        if(!degrees.isFinite())return
        val last=heading ?: degrees
        heading=(last+((degrees-last+540f)%360f-180f)*.22f+360f)%360f
        postInvalidateDelayed(frame)
    }
    private fun refresh(){
        val visible=isAttachedToWindow && isShown && windowVisibility==VISIBLE
        if(active==visible)return
        active=visible
        sensors?.close()
        sensors=null
        heading=null
        if(!visible)return
        invalidate()
        if(!compass)return
        val port=SceneSensors(context)
        sensors=port
        if(port.subscribe(SceneSensors.Channel.Rotation){ SensorManager.getRotationMatrixFromVector(matrix,it);bearing() })return
        var gravity:FloatArray?=null
        var magnetic:FloatArray?=null
        fun update(){
            val g=gravity ?: return
            val m=magnetic ?: return
            if(SensorManager.getRotationMatrix(matrix,null,g,m))bearing()
        }
        val a=port.subscribe(SceneSensors.Channel.Acceleration){gravity=it;update()}
        val b=port.subscribe(SceneSensors.Channel.MagneticField){magnetic=it;update()}
        if(!a || !b)port.close()
    }
    override fun onAttachedToWindow(){super.onAttachedToWindow();refresh()}
    override fun onWindowVisibilityChanged(v:Int){super.onWindowVisibilityChanged(v);refresh()}
    override fun onVisibilityChanged(view:View,v:Int){super.onVisibilityChanged(view,v);refresh()}
    override fun onDetachedFromWindow(){active=false;sensors?.close();sensors=null;super.onDetachedFromWindow()}

    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign=Paint.Align.CENTER
        typeface=Typeface.create("serif",Typeface.BOLD)
    }
    private val calendar=Calendar.getInstance()
    private val cream=0xffffe3a3.toInt()
    private val gold=0xffc39751.toInt()
    private val bronze=0xff805025.toInt()
    private val crimson=0xffec604c.toInt()
    private val enamel=0xff0a1726.toInt()
    private val markings=if(compass)listOf("N","NE","E","SE","S","SW","W","NW")
        else listOf("XII","I","II","III","IV","V","VI","VII","VIII","IX","X","XI")
    private val metal=SweepGradient(0f,0f,intArrayOf(bronze,cream,gold,bronze,cream,gold,bronze),null)
    private val dial=RadialGradient(0f,0f,108f,0xff23424c.toInt(),enamel,Shader.TileMode.CLAMP)
    private val hand=Path()
    private val scroll=Path().apply {
        moveTo(102f,0f);cubicTo(130f,-60f,167f,42f,188f,-8f)
        cubicTo(204f,-43f,146f,-50f,148f,-18f)
        cubicTo(150f,0f,181f,-6f,169f,-22f)
        moveTo(106f,0f);cubicTo(148f,-16f,134f,63f,206f,30f)
        moveTo(118f,-18f);cubicTo(157f,-94f,176f,-41f,205f,-73f)
    }
    override fun onDraw(canvas:Canvas)=with(canvas){
        if(width==0 || height==0)return@with
        drawColor(enamel)
        save()
        translate(width/2f,height/2f)
        val scale=min(width,height)/214f
        scale(scale,scale)
        fun paint(color:Int,stroke:Float=0f){
            ink.shader=null;ink.color=color;ink.strokeWidth=stroke
            ink.style=if(stroke==0f)Paint.Style.FILL else Paint.Style.STROKE
        }
        fun ring(r:Float,w:Float){
            paint(gold,w);ink.shader=metal;drawCircle(0f,0f,r,ink)
        }
        fun pointer(angle:Float,length:Float,w:Float,color:Int){
            save();rotate(angle);paint(color)
            hand.rewind();hand.moveTo(0f,-length);hand.lineTo(w,-length*.65f)
            hand.lineTo(w*.32f,14f);hand.lineTo(0f,20f);hand.lineTo(-w*.32f,14f)
            hand.lineTo(-w,-length*.65f);hand.close()
            drawPath(hand,ink);restore()
        }
        paint(bronze,.8f)
        repeat(4){save();scale(if(it%2==0)1f else -1f,if(it<2)1f else -1f);drawPath(scroll,ink);restore()}
        paint(enamel);ink.shader=dial;drawCircle(0f,0f,100f,ink)
        ring(100f,4f);ring(96f,.7f);ring(84f,.5f);ring(60f,1f);ring(56f,.5f)
        save()
        if(compass)rotate(-(heading ?: 0f))
        val count=if(compass)72 else 60
        repeat(count){
            val major=it%(count/markings.size)==0
            paint(if(major)cream else gold,if(major)1.9f else .7f)
            drawLine(0f,-94f,0f,if(major)-85f else -90f,ink)
            rotate(360f/count)
        }
        ink.textSize=if(compass)14f else 12f
        markings.forEachIndexed { i,label ->
            val angle=i*2*PI/markings.size
            paint(if(compass && i==0)crimson else cream)
            drawText(label,72f*sin(angle).toFloat(),4f-72f*cos(angle).toFloat(),ink)
        }
        repeat(24){
            paint(bronze,.5f);drawOval(-5f,-54f,5f,-10f,ink);rotate(15f)
        }
        if(compass){
            repeat(8){ pointer(it*45f,if(it%2==0)53f else 32f,4f,when(it){0->crimson;4->cream;else->gold}) }
            restore()
            paint(cream);ink.textSize=10f
            drawText(heading?.let { (it.roundToInt()%360).toString()+"°" } ?: "—",0f,-43f,ink)
            pointer(0f,104f,1.1f,crimson)
        }else{
            restore()
            calendar.timeInMillis=System.currentTimeMillis()
            val seconds=calendar.get(Calendar.SECOND)+calendar.get(Calendar.MILLISECOND)/1000f
            val minutes=calendar.get(Calendar.MINUTE)+seconds/60f
            pointer((calendar.get(Calendar.HOUR)+minutes/60f)*30f,51f,5f,gold)
            pointer(minutes*6f,81f,3.3f,cream)
            pointer(seconds*6f,91f,1.1f,crimson)
            if(active)postInvalidateDelayed(frame)
        }
        paint(gold);drawCircle(0f,0f,5f,ink);paint(enamel);drawCircle(0f,0f,2f,ink)
        restore()
    }
}
