package jp.crux.sitecamera

import android.annotation.SuppressLint
import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.os.Looper
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.Locale
import java.util.concurrent.Executors

/** 現在地と日本語の住所を保ち続ける。 */
class Locator(private val ctx: Context, private val onChange: (Locator) -> Unit) {
    var location: Location? = null
        private set
    var address: String = ""
        private set
    var place: String = ""   // 現場名に使う地名（例: 田無町）
        private set

    private val client = LocationServices.getFusedLocationProviderClient(ctx)
    private val geoExecutor = Executors.newSingleThreadExecutor()
    private var geocodedAt: Location? = null

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            location = loc
            val last = geocodedAt
            if (last == null || last.distanceTo(loc) > 25f || address.isEmpty()) {
                geocodedAt = loc
                geocode(loc)
            }
            onChange(this@Locator)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000L)
            .setMinUpdateIntervalMillis(2_000L)
            .build()
        try {
            client.requestLocationUpdates(req, callback, Looper.getMainLooper())
            client.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && location == null) {
                    location = loc
                    geocodedAt = loc
                    geocode(loc)
                    onChange(this)
                }
            }
        } catch (_: SecurityException) {
        }
    }

    fun stop() {
        client.removeLocationUpdates(callback)
    }

    private fun geocode(loc: Location) {
        geoExecutor.execute {
            try {
                @Suppress("DEPRECATION")
                val list: List<Address>? =
                    Geocoder(ctx, Locale.JAPAN).getFromLocation(loc.latitude, loc.longitude, 1)
                val a = list?.firstOrNull()
                if (a != null) {
                    address = formatAddress(a)
                    place = (a.subLocality ?: a.locality ?: a.subAdminArea ?: "").trim()
                    ctx.mainExecutor.execute { onChange(this) }
                }
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        fun formatAddress(a: Address): String {
            var line = a.getAddressLine(0) ?: ""
            line = line.replace(Regex("^日本、?"), "")
                .replace(Regex("〒\\d{3}-?\\d{4}\\s*"), "")
                .trim()
            return line
        }
    }
}
