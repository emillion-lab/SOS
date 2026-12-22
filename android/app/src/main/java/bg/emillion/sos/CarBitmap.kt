package bg.emillion.sos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Рисунката от CarArt като картинка с дадена ширина в пиксели. */
fun carBitmap(car: Car, width: Int): Bitmap {
    val k = width / CarArt.W
    val bmp = Bitmap.createBitmap(width, (CarArt.H * k).toInt(), Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    c.scale(k, k)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    for (s in CarArt.draw(car)) {
        val path = toPath(s.d)
        if (s.fill != 0) { paint.style = Paint.Style.FILL; paint.color = s.fill; c.drawPath(path, paint) }
        if (s.stroke != 0) { paint.style = Paint.Style.STROKE; paint.color = s.stroke; paint.strokeWidth = s.width; c.drawPath(path, paint) }
    }
    return bmp
}

private fun toPath(d: List<Any>): Path {
    val p = Path()
    var i = 0
    fun n() = d[i++] as Float
    while (i < d.size) when (d[i++]) {
        "M" -> p.moveTo(n(), n())
        "L" -> p.lineTo(n(), n())
        "C" -> p.cubicTo(n(), n(), n(), n(), n(), n())
        "Z" -> p.close()
    }
    return p
}
