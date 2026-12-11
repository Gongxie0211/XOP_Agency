package jp.crux.sitecamera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/** 写真の下に日本語の帯（日時・段階・現場名・住所・座標）を描き足す。元の写真は隠さない。 */
object Stamper {
    fun stamp(
        src: Bitmap,
        dateText: String,
        stage: Stage,
        siteName: String,
        photographer: String,
        address: String,
        coords: String,
        weather: String = "",
    ): Bitmap {
        val w = src.width
        val base = minOf(src.width, src.height).toFloat()
        val big = base * 0.050f
        val normal = base * 0.034f
        val pad = base * 0.025f
        val gap = normal * 0.45f

        val lines = listOf(
            "現場：$siteName" + if (photographer.isNotBlank()) "　撮影：$photographer" else "",
            "住所：" + address.ifBlank { "（取得できませんでした）" },
            coords,
        ) + if (weather.isNotBlank()) listOf("天気：$weather") else emptyList()
        val bandH = (pad * 2 + big + gap + lines.size * (normal + gap)).toInt()

        val out = Bitmap.createBitmap(w, src.height + bandH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(src, 0f, 0f, null)
        c.drawRect(0f, src.height.toFloat(), w.toFloat(), (src.height + bandH).toFloat(),
            Paint().apply { color = Color.rgb(20, 24, 30) })

        val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = big; typeface = Typeface.DEFAULT_BOLD
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(230, 230, 230); textSize = normal
        }

        var y = src.height + pad + big
        // 段階ラベル（色付きの箱）
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = big; typeface = Typeface.DEFAULT_BOLD
        }
        val labelW = labelPaint.measureText(stage.label) + pad
        val box = RectF(pad, y - big * 0.95f, pad + labelW, y + big * 0.25f)
        c.drawRoundRect(box, big * 0.2f, big * 0.2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = stage.color })
        c.drawText(stage.label, pad + pad / 2, y, labelPaint)
        c.drawText(dateText, pad + labelW + pad, y, bold)

        y += gap
        for (line in lines) {
            y += normal + gap
            c.drawText(ellipsize(line, text, w - pad * 2), pad, y, text)
        }
        val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(140, 160, 180); textSize = normal * 0.8f; textAlign = Paint.Align.RIGHT
        }
        c.drawText("CRUX現場カメラ", w - pad, y, brand)
        return out
    }

    private fun ellipsize(s: String, p: Paint, max: Float): String {
        if (p.measureText(s) <= max) return s
        var t = s
        while (t.isNotEmpty() && p.measureText("$t…") > max) t = t.dropLast(1)
        return "$t…"
    }
}
