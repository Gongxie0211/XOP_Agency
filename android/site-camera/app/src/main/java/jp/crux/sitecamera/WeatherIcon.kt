package jp.crux.sitecamera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

/** 天気マーク。機種ごとに絵文字の形が違うので、自分で描く（黒い背景の上に置く前提）。 */
object WeatherIcon {
    private val SUN = Color.rgb(255, 193, 7)
    private val MOON = Color.rgb(255, 224, 130)
    private val CLOUD = Color.rgb(224, 230, 236)
    private val RAIN = Color.rgb(64, 196, 255)

    fun bitmap(kind: WeatherKind, night: Boolean, size: Int): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            draw(Canvas(it), kind, night, 0f, 0f, size.toFloat())
        }

    fun draw(c: Canvas, kind: WeatherKind, night: Boolean, x: Float, y: Float, size: Float) {
        c.save()
        c.translate(x, y)
        c.scale(size / 100f, size / 100f)
        when (kind) {
            WeatherKind.SUNNY -> if (night) moon(c) else sun(c)
            WeatherKind.CLOUDY -> cloud(c, 14f)
            WeatherKind.RAIN -> { cloud(c, 0f); drops(c, listOf(30f, 50f, 70f)) }
            WeatherKind.SNOW -> { cloud(c, 0f); flakes(c, listOf(30f, 50f, 70f)) }
            WeatherKind.SLEET -> { cloud(c, 0f); drops(c, listOf(32f)); flakes(c, listOf(64f)) }
            WeatherKind.THUNDER -> { cloud(c, 0f); bolt(c) }
            WeatherKind.FOG -> fog(c)
        }
        c.restore()
    }

    private fun fill(col: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
    private fun line(col: Int, w: Float) = fill(col).apply {
        style = Paint.Style.STROKE; strokeWidth = w; strokeCap = Paint.Cap.ROUND
    }

    private fun sun(c: Canvas) {
        c.drawCircle(50f, 50f, 22f, fill(SUN))
        val p = line(SUN, 7f)
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
            c.drawLine(50 + dx * 32, 50 + dy * 32, 50 + dx * 43, 50 + dy * 43, p)
        }
    }

    private fun moon(c: Canvas) {
        val full = Path().apply { addCircle(48f, 50f, 34f, Path.Direction.CW) }
        val cut = Path().apply { addCircle(64f, 40f, 29f, Path.Direction.CW) }
        full.op(cut, Path.Op.DIFFERENCE)
        c.drawPath(full, fill(MOON))
    }

    private fun cloud(c: Canvas, dy: Float) {
        val p = fill(CLOUD)
        c.drawCircle(32f, 44f + dy, 16f, p)
        c.drawCircle(52f, 34f + dy, 22f, p)
        c.drawCircle(72f, 45f + dy, 15f, p)
        c.drawRoundRect(RectF(16f, 40f + dy, 87f, 60f + dy), 10f, 10f, p)
    }

    private fun drops(c: Canvas, xs: List<Float>) {
        val p = line(RAIN, 7f)
        xs.forEach { c.drawLine(it + 4, 70f, it - 4, 90f, p) }
    }

    private fun flakes(c: Canvas, xs: List<Float>) {
        val p = line(Color.WHITE, 4f)
        xs.forEach { x ->
            for (i in 0 until 3) {
                val a = Math.toRadians(i * 60.0 + 30)
                val dx = cos(a).toFloat() * 9; val dy = sin(a).toFloat() * 9
                c.drawLine(x - dx, 80 - dy, x + dx, 80 + dy, p)
            }
        }
    }

    private fun bolt(c: Canvas) {
        c.drawPath(Path().apply {
            moveTo(54f, 62f); lineTo(38f, 82f); lineTo(49f, 82f); lineTo(43f, 98f)
            lineTo(64f, 76f); lineTo(52f, 76f); lineTo(60f, 62f); close()
        }, fill(SUN))
    }

    private fun fog(c: Canvas) {
        val p = line(CLOUD, 8f)
        c.drawLine(24f, 28f, 76f, 28f, p); c.drawLine(14f, 46f, 86f, 46f, p)
        c.drawLine(22f, 64f, 78f, 64f, p); c.drawLine(32f, 82f, 68f, 82f, p)
    }
}
