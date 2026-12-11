package jp.crux.sitecamera

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 撮影の段階。folder は保存先フォルダ名（並び順のため番号付き）。 */
enum class Stage(val label: String, val folder: String, val color: Int) {
    BEFORE("施工前", "01_施工前", 0xFFE65100.toInt()),
    AFTER("施工後", "02_施工後", 0xFF1565C0.toInt()),
    MONTH1("1か月後", "03_1か月後", 0xFF2E7D32.toInt()),
    MONTH3("3か月後", "04_3か月後", 0xFF6A1B9A.toInt());
}

data class Site(
    val id: String,
    val name: String,       // 例: 20261211_田無
    val customer: String,   // お客様名（写真には入れない）
    val address: String,
    val lat: Double,
    val lng: Double,
    val webOk: Boolean,
    val memo: String,
    val createdAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("customer", customer)
        .put("address", address).put("lat", lat).put("lng", lng)
        .put("webOk", webOk).put("memo", memo).put("createdAt", createdAt)

    companion object {
        fun fromJson(o: JSONObject) = Site(
            id = o.getString("id"),
            name = o.getString("name"),
            customer = o.optString("customer"),
            address = o.optString("address"),
            lat = o.optDouble("lat", 0.0),
            lng = o.optDouble("lng", 0.0),
            webOk = o.optBoolean("webOk", false),
            memo = o.optString("memo"),
            createdAt = o.optLong("createdAt"),
        )
    }
}

object Store {
    private const val PREFS = "site_camera"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun sites(ctx: Context): List<Site> {
        val raw = prefs(ctx).getString("sites", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { Site.fromJson(arr.getJSONObject(it)) }
            .sortedByDescending { it.createdAt }
    }

    fun saveSites(ctx: Context, list: List<Site>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString("sites", arr.toString()).apply()
    }

    fun addSite(ctx: Context, site: Site) {
        saveSites(ctx, sites(ctx).filter { it.id != site.id } + site)
    }

    fun removeSite(ctx: Context, id: String) {
        saveSites(ctx, sites(ctx).filter { it.id != id })
    }

    fun site(ctx: Context, id: String): Site? = sites(ctx).firstOrNull { it.id == id }

    fun photographer(ctx: Context): String = prefs(ctx).getString("photographer", "") ?: ""

    fun setPhotographer(ctx: Context, name: String) =
        prefs(ctx).edit().putString("photographer", name).apply()

    fun count(ctx: Context, siteId: String, stage: Stage): Int =
        prefs(ctx).getInt("count_${siteId}_${stage.name}", 0)

    fun increment(ctx: Context, siteId: String, stage: Stage): Int {
        val n = count(ctx, siteId, stage) + 1
        prefs(ctx).edit().putInt("count_${siteId}_${stage.name}", n).apply()
        return n
    }
}
