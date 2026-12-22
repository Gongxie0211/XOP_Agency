package jp.crux.sitecamera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/** 写真の下に日本語の帯（日時・段階・現場名・住所・座標・天気）を描き足す。元の写真は隠さない。 */
object Stamper {
    fun stamp(
        src: Bitmap,
        dateText: String,
        stage: Stage,
        siteName: String,
        photographer: String,
        address: String,
        coords: String,
        weather: WeatherInfo?,
    ): Bitmap {
        val w = src.width
        val base = minOf(src.width, src.height).toFloat()
        val labelSize = base * 0.066f
        val dateSize = base * 0.046f
        val normal = base * 0.038f
        val pad = base * 0.025f
        val gap = normal * 0.42f
        val iconSize = normal * 2.1f
        val max = w - pad * 2

        val label = paint(stage.textColor, labelSize, bold = true)
        val date = paint(Color.WHITE, dateSize, bold = true)
        val text = paint(Color.rgb(235, 235, 235), normal)
        val small = paint(Color.rgb(165, 180, 195), normal * 0.78f)

        val rows = listOf(
            "現場：$siteName" + if (photographer.isNotBlank()) "　撮影：$photographer" else "",
            "住所：$address",
            coords,
        ).flatMap { wrap(it, text, max) }

        val kind = weather?.kind
        val kindPaint = paint(Color.WHITE, normal * 1.25f, bold = true)
        val wxIndent = if (kind != null) iconSize + pad * 0.5f + kindPaint.measureText(kind.label) + pad * 0.8f else 0f
        val wxRows = weather?.let { wrap((if (kind == null) "天気：" else "") + it.values, text, max - wxIndent) }.orEmpty()
        val wxH = if (weather == null) 0f
            else maxOf(if (kind != null) iconSize else 0f, wxRows.size * (normal + gap)) + gap

        val headH = labelSize * 1.35f
        val bandH = (pad + headH + gap + rows.size * (normal + gap) + gap + wxH + small.textSize + pad).toInt()

        val out = Bitmap.createBitmap(w, src.height + bandH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(src, 0f, 0f, null)
        c.drawRect(0f, src.height.toFloat(), w.toFloat(), out.height.toFloat(),
            Paint().apply { color = Color.rgb(20, 24, 30) })

        // 段階ラベル（色付きの箱）と日時
        var y = src.height + pad
        val box = RectF(pad, y, pad + label.measureText(stage.label) + pad * 1.2f, y + headH)
        c.drawRoundRect(box, labelSize * 0.2f, labelSize * 0.2f, fill(stage.color))
        c.drawRoundRect(box, labelSize * 0.2f, labelSize * 0.2f, fill(Color.WHITE).apply {
            style = Paint.Style.STROKE; strokeWidth = labelSize * 0.06f
        })
        c.drawText(stage.label, box.left + pad * 0.6f, middle(box.centerY(), label), label)
        val dateX = box.right + pad
        while (date.measureText(dateText) > w - pad - dateX) date.textSize *= 0.96f
        c.drawText(dateText, dateX, middle(box.centerY(), date), date)

        y += headH + gap
        for (r in rows) { y += normal; c.drawText(r, pad, y, text); y += gap }
        y += gap

        if (weather != null) {
            val inner = wxH - gap
            if (kind != null) {
                WeatherIcon.draw(c, kind, weather.night, pad, y + (inner - iconSize) / 2, iconSize)
                c.drawText(kind.label, pad + iconSize + pad * 0.5f, middle(y + inner / 2, kindPaint), kindPaint)
            }
            var ty = y + (inner - wxRows.size * (normal + gap) + gap) / 2
            for (r in wxRows) { ty += normal; c.drawText(r, pad + wxIndent, ty, text); ty += gap }
            y += wxH
        }
        y += small.textSize * 0.9f
        weather?.let { c.drawText("天気の出典：${it.source}", pad, y, small) }
        small.textAlign = Paint.Align.RIGHT
        c.drawText("CRUX現場カメラ", w - pad, y, small)
        return out
    }

    private fun fill(col: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }

    private fun paint(col: Int, size: Float, bold: Boolean = false) = fill(col).apply {
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /** 文字の中心を cy に合わせるためのベースライン */
    private fun middle(cy: Float, p: Paint) = cy - (p.ascent() + p.descent()) / 2

    /** 幅に入らない行を折り返す。空白があれば空白で、なければ文字の途中で切る。 */
    private fun wrap(s: String, p: Paint, max: Float): List<String> {
        val out = mutableListOf<String>()
        var rest = s
        while (rest.isNotEmpty()) {
            val n = p.breakText(rest, true, max, null).coerceAtLeast(1)
            if (n >= rest.length) { out += rest; break }
            val space = rest.substring(0, n + 1).indexOfLast { it == ' ' || it == '　' }
            val cut = if (space > n / 2) space else n
            out += rest.substring(0, cut)
            rest = rest.substring(cut).trimStart(' ', '　')
        }
        return out
    }
}
