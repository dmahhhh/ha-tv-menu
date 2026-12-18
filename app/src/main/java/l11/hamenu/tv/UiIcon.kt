package l11.hamenu.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** Small native, resolution-independent line icons for remote navigation and notifications. */
class UiIcon(ctx: Context, private val icon: String, private val tint: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint; strokeWidth = 1.65f; style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    fun setTint(color: Int) { if (p.color != color) { p.color = color; invalidate() } }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat(); if (size <= 0) return
        canvas.save(); canvas.translate((width-size)/2, (height-size)/2); canvas.scale(size/24f, size/24f)
        fun line(x: Float,y: Float,x2: Float,y2: Float) = canvas.drawLine(x,y,x2,y2,p)
        fun rect(l: Float,t: Float,r: Float,b: Float,radius: Float=2f) = canvas.drawRoundRect(l,t,r,b,radius,radius,p)
        fun circle(x: Float,y: Float,r: Float) = canvas.drawCircle(x,y,r,p)
        fun path(vararg xy: Float) { val path = Path();path.moveTo(xy[0],xy[1]);for(i in 2 until xy.size step 2)path.lineTo(xy[i],xy[i+1]);canvas.drawPath(path,p) }
        when (icon) {
            "light", "lightbulb" -> { canvas.drawPath(Path().apply { moveTo(9f,18f);lineTo(9f,15f);cubicTo(2f,11f,5f,3f,12f,3f);cubicTo(19f,3f,22f,11f,15f,15f);lineTo(15f,18f);close() },p);line(10f,21f,14f,21f) }
            "thermometer", "climate" -> { canvas.drawPath(Path().apply { moveTo(9f,5f);quadTo(9f,2f,12f,2f);quadTo(15f,2f,15f,5f);lineTo(15f,14f);cubicTo(21f,18f,16f,23f,12f,22f);cubicTo(7f,23f,3f,18f,9f,14f);close() },p);line(12f,7f,12f,17f);circle(12f,18f,1.3f) }
            "power", "switch" -> { canvas.drawArc(3f,3f,21f,21f,-45f,270f,false,p);line(12f,2f,12f,12f) }
            "blinds", "cover" -> { rect(3f,4f,21f,20f);for(y in 8..16 step 4)line(3f,y.toFloat(),21f,y.toFloat());line(17f,5f,17f,20f) }
            "sparkles", "scene" -> { path(12f,2f,14.4f,9.6f,22f,12f,14.4f,14.4f,12f,22f,9.6f,14.4f,2f,12f,9.6f,9.6f,12f,2f) }
            "sliders", "settings" -> { for((x,y) in listOf(5f to 9f,12f to 15f,19f to 6f)){line(x,2f,x,y-2);line(x,y+2,x,22f);circle(x,y,2f)} }
            "washer", "washing-machine", "dryer", "laundry" -> { rect(4f,2f,20f,22f);line(4f,7f,20f,7f);circle(12f,14f,4.5f);line(7f,4.5f,9f,4.5f);line(15f,4.5f,17f,4.5f) }
            "check", "success" -> { circle(12f,12f,10f);path(7f,12f,10f,15f,17f,8f) }
            "warning", "alert" -> { path(12f,3f,22f,21f,2f,21f,12f,3f);line(12f,9f,12f,14f);circle(12f,17.5f,.5f) }
            "fan" -> { circle(12f,12f,2f); for (a in listOf(0f,120f,240f)) { canvas.save();canvas.rotate(a,12f,12f);canvas.drawOval(10f,2f,16f,10f,p);canvas.restore() } }
            "tv" -> { rect(2f,4f,22f,18f);line(7f,22f,17f,22f);line(12f,18f,12f,22f) }
            "plug" -> { rect(6f,8f,18f,16f);line(9f,3f,9f,8f);line(15f,3f,15f,8f);path(12f,16f,12f,21f,17f,21f) }
            "lock" -> { rect(5f,10f,19f,22f);canvas.drawArc(8f,2f,16f,14f,180f,180f,false,p);line(8f,8f,8f,10f);line(16f,8f,16f,10f);circle(12f,16f,1f) }
            "camera" -> { rect(3f,7f,21f,20f);path(7f,7f,9f,4f,15f,4f,17f,7f);circle(12f,13.5f,3.8f) }
            "door", "doorbell" -> { rect(5f,2f,19f,22f);circle(15.5f,12f,.8f) }
            else -> { path(4f,17f,6f,14f,6f,8f,8f,5f,12f,4f,16f,5f,18f,8f,18f,14f,20f,17f,4f,17f);canvas.drawArc(9f,17f,15f,22f,0f,180f,false,p);line(12f,2f,12f,4f) }
        }
        canvas.restore()
    }
}
