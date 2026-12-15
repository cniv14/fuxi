package cn.fuxi.input.fuxi

import android.content.Context
import android.view.ViewGroup

/** Same rectangular hit targets and drawing bounds in portrait and landscape. */
internal class KeyboardGrid(context:Context,private val page:KeyPage):ViewGroup(context) {
    private var cells=emptyList<Slot>()
    init { isMotionEventSplittingEnabled=true }
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val w=MeasureSpec.getSize(widthMeasureSpec)
        val h=MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w,h)
        cells=page.slots(w,h)
        cells.forEachIndexed { i,b ->
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(b.right-b.left,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(b.bottom-b.top,MeasureSpec.EXACTLY))
        }
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        cells.forEachIndexed { i,bounds -> with(bounds) { getChildAt(i).layout(left,top,right,bottom) } }
    }
}
