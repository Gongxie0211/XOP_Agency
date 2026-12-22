package jp.crux.sitecamera

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

enum class WeatherKind(val label: String) {
    SUNNY("晴れ"), CLOUDY("くもり"), RAIN("雨"), SLEET("みぞれ"), SNOW("雪"), FOG("霧"), THUNDER("雷");

    val wet: Boolean get() = this == RAIN || this == SLEET || this == SNOW || this == THUNDER
}

/** アメダスの値から、晴れ・くもり・雨・雪などを決める。 */
object WeatherJudge {
    /** 気象庁の自動観測の天気コード（0晴 1曇 2煙霧 3霧 4降水 5霧雨 … 16雷） */
    fun fromOfficial(code: Int?): WeatherKind? = when (code) {
        0 -> WeatherKind.SUNNY
        1, 2 -> WeatherKind.CLOUDY
        3 -> WeatherKind.FOG
        4, 5, 6, 7, 8, 13 -> WeatherKind.RAIN
        9 -> WeatherKind.SLEET
        10, 11, 12, 14, 15 -> WeatherKind.SNOW
        16 -> WeatherKind.THUNDER
        else -> null
    }

    /**
     * 近くの雨量計と日照計を先に見る。それで決まらない夜などは、気象台の天気を使う。
     * 気象台は離れていることがあるので、雨や霧は15km以内のときだけ採用する。
     */
    fun judge(
        rain10m: Double?, sun10m: Double?, temp: Double?,
        officialCode: Int?, officialKm: Double, sunElevation: Double,
    ): WeatherKind? {
        val official = fromOfficial(officialCode)
        val closeOfficial = if (officialKm <= 15.0) official else null
        if (rain10m != null && rain10m > 0) {
            if (closeOfficial?.wet == true) return closeOfficial
            return if (temp != null && temp <= 1.0) WeatherKind.SNOW else WeatherKind.RAIN
        }
        val daytime = sunElevation > 5.0
        if (daytime && sun10m != null && sun10m >= 3.0) return WeatherKind.SUNNY
        if (closeOfficial != null && (closeOfficial.wet || closeOfficial == WeatherKind.FOG)) return closeOfficial
        if (daytime && sun10m != null) return WeatherKind.CLOUDY
        return official?.takeIf { it == WeatherKind.SUNNY || it == WeatherKind.CLOUDY }
    }

    /** 太陽の高さ（度）。マイナスは日没後。誤差は1度ほど。 */
    fun sunElevation(lat: Double, lng: Double, utcMillis: Long): Double {
        val days = utcMillis / 86_400_000.0 - 10957.5 // 2000-01-01 12:00 UTC から
        val g = Math.toRadians(357.529 + 0.98560028 * days)
        val lambda = Math.toRadians(280.459 + 0.98564736 * days + 1.915 * sin(g) + 0.020 * sin(2 * g))
        val e = Math.toRadians(23.439)
        val dec = asin(sin(e) * sin(lambda))
        val ra = Math.atan2(cos(e) * sin(lambda), cos(lambda))
        val sidereal = Math.toRadians(280.46062 + 360.98564737 * days + lng)
        val la = Math.toRadians(lat)
        return Math.toDegrees(asin(sin(la) * sin(dec) + cos(la) * cos(dec) * cos(sidereal - ra)))
    }
}
