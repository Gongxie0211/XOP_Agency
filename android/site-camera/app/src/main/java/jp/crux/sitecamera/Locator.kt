package jp.crux.sitecamera

import android.annotation.SuppressLint
import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 現在地と日本語の住所を保ち続ける。
 * 写真の証拠になるので、古い位置・離れた場所の住所・誤差の大きい住所は返さない。
 */
class Locator(private val ctx: Context, private val onChange: (Locator) -> Unit) {
    private var latest: Location? = null
    private var addressText = ""
    private var placeText = ""
    private var addressAt: Location? = null   // addressText を調べた位置
    private var lookingUp = false
    private var lookupAfter = 0L

    /** 使える現在地（10分より古ければ null） */
    val location: Location? get() = latest?.takeIf { ageMs(it) < MAX_AGE_MS }

    /** 何分前の位置か。2分以内なら 0 */
    val staleMinutes: Int get() = location?.let { ageMs(it) }?.takeIf { it > 120_000L }
        ?.let { (it / 60_000L).toInt() } ?: 0

    val inaccurate: Boolean get() = (location?.accuracy ?: 0f) > MAX_ERROR_M

    val address: String get() = if (addressValid()) addressText else ""

    /** 現場名に使う地名（例: 田無町） */
    val place: String get() = if (addressValid()) placeText else ""

    private fun addressValid(): Boolean {
        val loc = location ?: return false
        val at = addressAt ?: return false
        return !inaccurate && at.distanceTo(loc) <= 60f
    }

    private val client = LocationServices.getFusedLocationProviderClient(ctx)
    private val geoExecutor = Executors.newSingleThreadExecutor()

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { accept(it) }
        }
    }

    private fun accept(loc: Location) {
        latest = loc
        val at = addressAt
        val need = loc.accuracy <= MAX_ERROR_M && (at == null || at.distanceTo(loc) > 25f)
        if (need && !lookingUp && SystemClock.elapsedRealtime() >= lookupAfter) lookUp(loc)
        onChange(this)
    }

    @SuppressLint("MissingPermission")
    fun start() {
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000L)
            .setMinUpdateIntervalMillis(2_000L)
            .build()
        try {
            client.requestLocationUpdates(req, callback, Looper.getMainLooper())
            client.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && latest == null && ageMs(loc) < 120_000L) accept(loc)
            }
        } catch (_: SecurityException) {
        }
    }

    fun stop() {
        client.removeLocationUpdates(callback)
        geoExecutor.shutdown()
    }

    private fun lookUp(loc: Location) {
        if (geoExecutor.isShutdown) return
        lookingUp = true
        geoExecutor.execute {
            val found = try {
                @Suppress("DEPRECATION")
                Geocoder(ctx, Locale.JAPAN).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
            } catch (_: Exception) {
                null
            }
            ContextCompat.getMainExecutor(ctx).execute {
                lookingUp = false
                if (found != null) {
                    addressText = formatAddress(found)
                    placeText = (found.subLocality ?: found.locality ?: found.subAdminArea ?: "").trim()
                    addressAt = loc
                    onChange(this)
                } else {
                    lookupAfter = SystemClock.elapsedRealtime() + 10_000L // 電波が弱い時は少し待ってやり直す
                }
            }
        }
    }

    companion object {
        private const val MAX_AGE_MS = 10 * 60_000L
        private const val MAX_ERROR_M = 100f

        private fun ageMs(l: Location) =
            (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L

        fun formatAddress(a: Address): String {
            var line = a.getAddressLine(0) ?: ""
            line = line.replace(Regex("^日本、?"), "")
                .replace(Regex("〒\\d{3}-?\\d{4}\\s*"), "")
                .trim()
            return line
        }
    }
}
