package jp.crux.sitecamera

import android.content.Context
import android.location.Location
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sqrt

/** ある場所・時刻の天気。kind が null のときは、晴れ・くもりなどを判定できなかった。 */
data class WeatherInfo(
    val kind: WeatherKind?,
    val night: Boolean,
    val values: String,   // 例: 気温12.3℃ 湿度65% 雨量0.0mm/h 風2.1m/s
    val source: String,   // 例: 気象庁アメダス 練馬 14:20
    val lat: Double,
    val lng: Double,
    val fetchedAt: Long,
) {
    val summary: String get() = listOfNotNull(kind?.label, values).joinToString(" ") + "（$source）"
}

/**
 * 気象庁アメダス（公開データ）から、いちばん近い観測所の最新の値を取る。
 * 出典：気象庁ホームページ（https://www.jma.go.jp/bosai/amedas/）
 */
class Weather(private val ctx: Context, private val onChange: () -> Unit) {
    @Volatile private var info: WeatherInfo? = null
    @Volatile private var fetching = false
    @Volatile private var retryAfter = 0L
    private val exec = Executors.newSingleThreadExecutor()

    /** 今の場所で使える天気。古いもの・離れた場所のものは返さない。 */
    fun current(loc: Location?): WeatherInfo? {
        val i = info ?: return null
        if (loc == null) return null
        if (System.currentTimeMillis() - i.fetchedAt > MAX_AGE_MS) return null
        if (dist(loc.latitude, loc.longitude, i.lat, i.lng) > 10.0) return null
        return i
    }

    fun update(lat: Double, lng: Double) {
        val now = System.currentTimeMillis()
        val i = info
        val fresh = i != null && now - i.fetchedAt < 10 * 60_000L && dist(lat, lng, i.lat, i.lng) <= 3.0
        if (fresh || fetching || now < retryAfter || exec.isShutdown) return
        fetching = true
        exec.execute {
            try {
                info = fetch(lat, lng)
                ContextCompat.getMainExecutor(ctx).execute { onChange() }
            } catch (_: Exception) {
                retryAfter = System.currentTimeMillis() + 30_000L
            } finally {
                fetching = false
            }
        }
    }

    fun close() = exec.shutdown()

    private class Station(val code: String, val name: String, val km: Double)

    private fun fetch(lat: Double, lng: Double): WeatherInfo {
        val table = stationTable()
        val near = table.keys().asSequence().map { code ->
            val o = table.getJSONObject(code)
            val la = o.getJSONArray("lat").let { it.getDouble(0) + it.getDouble(1) / 60.0 }
            val lo = o.getJSONArray("lon").let { it.getDouble(0) + it.getDouble(1) / 60.0 }
            Station(code, o.optString("kjName"), dist(lat, lng, la, lo))
        }.filter { it.km <= 60.0 }.sortedBy { it.km }.toList()

        // 例 2026-12-11T23:30:00+09:00 → 20261211233000
        val latest = get("$BASE/data/latest_time.txt").trim()
        val stamp = latest.substring(0, 19).replace(Regex("[-T:]"), "")
        val hourStamp = stamp.substring(0, 10) + "0000"
        val now = JSONObject(get("$BASE/data/map/$stamp.json"))
        // 気象台の「天気」は毎正時にだけ入る
        val hourly = if (hourStamp == stamp) now else try {
            JSONObject(get("$BASE/data/map/$hourStamp.json"))
        } catch (_: Exception) { JSONObject() }

        fun value(map: JSONObject, s: Station, key: String): Double? {
            val a = map.optJSONObject(s.code)?.optJSONArray(key) ?: return null
            return if (a.isNull(0) || a.optInt(1, 0) > 1) null else a.getDouble(0)
        }
        fun nearest(map: JSONObject, key: String, maxKm: Double): Pair<Station, Double>? =
            near.asSequence().takeWhile { it.km <= maxKm }
                .firstNotNullOfOrNull { s -> value(map, s, key)?.let { s to it } }

        val temp = nearest(now, "temp", 40.0) ?: throw RuntimeException("近くに観測所がありません")
        val hum = nearest(now, "humidity", 40.0)
        val rain1h = nearest(now, "precipitation1h", 20.0)
        val wind = nearest(now, "wind", 40.0)
        val official = nearest(hourly, "weather", 60.0)

        val elevation = WeatherJudge.sunElevation(lat, lng, utcOf(stamp))
        val kind = WeatherJudge.judge(
            rain10m = nearest(now, "precipitation10m", 20.0)?.second,
            sun10m = nearest(now, "sun10m", 30.0)?.second,
            temp = temp.second,
            officialCode = official?.second?.toInt(),
            officialKm = official?.first?.km ?: Double.MAX_VALUE,
            sunElevation = elevation,
        )
        val values = listOfNotNull(
            String.format(Locale.US, "気温%.1f℃", temp.second),
            hum?.let { "湿度${it.second.toInt()}%" },
            rain1h?.let { String.format(Locale.US, "雨量%.1fmm/h", it.second) },
            wind?.let { String.format(Locale.US, "風%.1fm/s", it.second) },
        ).joinToString(" ")
        val time = stamp.substring(8, 10) + ":" + stamp.substring(10, 12)
        return WeatherInfo(kind, elevation < 0, values, "気象庁アメダス ${temp.first.name} $time",
            lat, lng, System.currentTimeMillis())
    }

    /** 観測所の一覧は大きいので、1週間ごとに取り直してスマホに置いておく。 */
    private fun stationTable(): JSONObject {
        val f = File(ctx.cacheDir, "amedastable.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 7 * 86_400_000L) {
            try { return JSONObject(f.readText()) } catch (_: Exception) { f.delete() }
        }
        val text = get("$BASE/const/amedastable.json")
        val table = JSONObject(text)
        f.writeText(text)
        return table
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "CruxSiteCamera/1.0")
        if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    companion object {
        private const val BASE = "https://www.jma.go.jp/bosai/amedas"
        private const val MAX_AGE_MS = 60 * 60_000L

        /** 日本時間の yyyyMMddHHmmss を UTC のミリ秒にする */
        private fun utcOf(stamp: String): Long = Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply {
            clear()
            set(stamp.substring(0, 4).toInt(), stamp.substring(4, 6).toInt() - 1, stamp.substring(6, 8).toInt(),
                stamp.substring(8, 10).toInt(), stamp.substring(10, 12).toInt())
        }.timeInMillis

        /** おおよその距離（km） */
        fun dist(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
            val dy = (la1 - la2) * 111.0
            val dx = (lo1 - lo2) * 111.0 * cos(Math.toRadians(la1))
            return sqrt(dx * dx + dy * dy)
        }
    }
}
