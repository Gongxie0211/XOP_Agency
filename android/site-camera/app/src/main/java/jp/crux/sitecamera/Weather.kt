package jp.crux.sitecamera

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * 気象庁アメダス（公開データ）から、いちばん近い観測所の最新の気温・湿度・雨量・風を取る。
 * 出典：気象庁ホームページ（https://www.jma.go.jp/bosai/amedas/）
 */
class Weather(private val ctx: Context, private val onChange: () -> Unit) {
    @Volatile var text: String = ""
        private set
    private var fetchedAt = 0L
    private var fetchedLat = 0.0
    private var fetchedLng = 0.0
    private val exec = Executors.newSingleThreadExecutor()

    fun update(lat: Double, lng: Double) {
        val now = System.currentTimeMillis()
        val moved = dist(lat, lng, fetchedLat, fetchedLng) > 3.0
        if (!moved && now - fetchedAt < 10 * 60_000L) return
        fetchedAt = now; fetchedLat = lat; fetchedLng = lng
        exec.execute {
            try {
                text = fetch(lat, lng)
                ctx.mainExecutor.execute { onChange() }
            } catch (_: Exception) {
                fetchedAt = 0L // 次の位置更新でやり直す
            }
        }
    }

    private fun fetch(lat: Double, lng: Double): String {
        val table = stationTable()
        // 近い順に、気温のある観測所を探す
        val near = table.keys().asSequence().map { code ->
            val o = table.getJSONObject(code)
            val la = o.getJSONArray("lat").let { it.getDouble(0) + it.getDouble(1) / 60.0 }
            val lo = o.getJSONArray("lon").let { it.getDouble(0) + it.getDouble(1) / 60.0 }
            Triple(code, o.optString("kjName"), dist(lat, lng, la, lo))
        }.sortedBy { it.third }.take(6).toList()

        val latest = get("https://www.jma.go.jp/bosai/amedas/data/latest_time.txt").trim()
        // 例 2026-12-11T23:30:00+09:00
        val ymd = latest.substring(0, 10).replace("-", "")
        val hour = latest.substring(11, 13).toInt()
        val block = String.format("%02d", hour / 3 * 3)

        var temp: String? = null; var hum: String? = null; var rain: String? = null
        var wind: String? = null; var place = ""; var time = ""
        for ((code, name, _) in near) {
            val data = try {
                JSONObject(get("https://www.jma.go.jp/bosai/amedas/data/point/$code/${ymd}_$block.json"))
            } catch (_: Exception) { continue }
            val lastKey = data.keys().asSequence().maxOrNull() ?: continue
            val d = data.getJSONObject(lastKey)
            fun v(k: String): Double? = d.optJSONArray(k)?.let { a ->
                if (a.isNull(0) || a.optInt(1, 0) != 0) null else a.getDouble(0)
            }
            if (temp == null) v("temp")?.let {
                temp = String.format("%.1f℃", it); place = name
                time = lastKey.substring(8, 10) + ":" + lastKey.substring(10, 12)
            }
            if (hum == null) v("humidity")?.let { hum = "湿度${it.toInt()}%" }
            if (rain == null) v("precipitation1h")?.let { rain = String.format("雨量%.1fmm/h", it) }
            if (wind == null) v("wind")?.let { wind = String.format("風%.1fm/s", it) }
            if (temp != null && hum != null && rain != null && wind != null) break
        }
        if (temp == null) return ""
        val parts = listOfNotNull("気温" + temp, hum, rain, wind)
        return parts.joinToString(" ") + "（アメダス$place $time）"
    }

    /** 観測所の一覧は大きいので、1週間ごとに取り直してスマホに置いておく。 */
    private fun stationTable(): JSONObject {
        val f = File(ctx.cacheDir, "amedastable.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 7 * 86_400_000L) {
            f.writeText(get("https://www.jma.go.jp/bosai/amedas/const/amedastable.json"))
        }
        return JSONObject(f.readText())
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "CruxSiteCamera/1.0")
        if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    companion object {
        /** おおよその距離（km） */
        fun dist(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
            val dy = (la1 - la2) * 111.0
            val dx = (lo1 - lo2) * 111.0 * cos(Math.toRadians(la1))
            return sqrt(dx * dx + dy * dy)
        }
    }
}
