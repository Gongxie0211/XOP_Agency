package jp.crux.sitecamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class WeatherJudgeTest {
    private fun judge(rain: Double? = 0.0, sun: Double? = 0.0, temp: Double? = 15.0,
                      code: Int? = null, km: Double = 5.0, elev: Double = 30.0) =
        WeatherJudge.judge(rain, sun, temp, code, km, elev)

    @Test fun 日が照っていれば晴れ() = assertEquals(WeatherKind.SUNNY, judge(sun = 10.0, code = 1))
    @Test fun 昼に日が照っていなければくもり() = assertEquals(WeatherKind.CLOUDY, judge(sun = 0.0))
    @Test fun 雨量があれば雨() = assertEquals(WeatherKind.RAIN, judge(rain = 0.5, sun = 10.0))
    @Test fun 寒くて雨量があれば雪() = assertEquals(WeatherKind.SNOW, judge(rain = 0.5, temp = 0.5))
    @Test fun 雨量計に出ない霧雨は近くの気象台で分かる() = assertEquals(WeatherKind.RAIN, judge(code = 5))
    @Test fun 遠い気象台の雨は使わない() = assertEquals(WeatherKind.CLOUDY, judge(code = 7, km = 40.0))
    @Test fun 夜は気象台の天気を使う() = assertEquals(WeatherKind.SUNNY, judge(code = 0, km = 40.0, elev = -20.0))
    @Test fun 夜に気象台がなければ決めない() = assertNull(judge(code = null, elev = -20.0))

    @Test fun 太陽の高さ() {
        // 東京 2026-12-22 南中（11:39 JST）は約30.9度。18時は日没後
        val noon = Instant.parse("2026-12-22T02:39:00Z").toEpochMilli()
        assertEquals(30.9, WeatherJudge.sunElevation(35.68, 139.77, noon), 0.5)
        val evening = Instant.parse("2026-12-22T09:00:00Z").toEpochMilli()
        assert(WeatherJudge.sunElevation(35.68, 139.77, evening) < -10)
    }
}
