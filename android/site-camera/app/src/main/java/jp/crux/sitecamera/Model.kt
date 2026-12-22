package jp.crux.sitecamera

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 撮影の段階。folder は保存先フォルダ名（並び順のため番号付き）。 */
enum class Stage(val label: String, val folder: String, val color: Int, val textColor: Int) {
    // 色は、日なたでも、色の見え方が違う人でも区別しやすい組み合わせ。ボタンと写真の帯で同じ色を使う。
    BEFORE("施工前", "01_施工前", 0xFFFF8F00.toInt(), 0xFF000000.toInt()),
    DURING("施工中", "02_施工中", 0xFFFFFFFF.toInt(), 0xFF000000.toInt()),
    AFTER("施工後", "03_施工後", 0xFF40C4FF.toInt(), 0xFF000000.toInt()),
    MONTH1("1か月後", "04_1か月後", 0xFF00897B.toInt(), 0xFF000000.toInt()),
    MONTH3("3か月後", "05_3か月後", 0xFF6A1B9A.toInt(), 0xFFFFFFFF.toInt());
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

    /** 送信先（Apps Script のURL）と合言葉。ビルド時の値がなければ、貼り付けた設定を使う。 */
    fun uploadUrl(ctx: Context): String =
        BuildConfig.UPLOAD_URL.ifBlank { prefs(ctx).getString("uploadUrl", "") ?: "" }

    fun uploadKey(ctx: Context): String =
        BuildConfig.UPLOAD_KEY.ifBlank { prefs(ctx).getString("uploadKey", "") ?: "" }

    fun setUpload(ctx: Context, url: String, key: String) =
        prefs(ctx).edit().putString("uploadUrl", url).putString("uploadKey", key).apply()

    /**
     * 「CRUX現場カメラ設定」で始まる文字（LINEで配る）から送信先を読み取る。
     * 形式: CRUX現場カメラ設定 <URL> <合言葉>
     */
    fun applySetupText(ctx: Context, text: String): Boolean {
        val t = text.trim()
        // リンク1つの形式：https://script.google.com/macros/s/…/exec?k=合言葉
        // （LINEではリンクを長押し→コピーで、この形のまま取れる）
        Regex("https://script\\.google\\.com/macros/s/[A-Za-z0-9_-]+/exec\\?k=([A-Za-z0-9_-]+)")
            .find(t)?.let { m ->
                val url = m.value.substringBefore("?")
                val key = m.groupValues[1]
                if (url == uploadUrl(ctx) && key == uploadKey(ctx)) return false
                setUpload(ctx, url, key)
                return true
            }
        if (!t.startsWith(SETUP_PREFIX)) return false
        val parts = t.removePrefix(SETUP_PREFIX).trim().split(Regex("\\s+"))
        if (parts.size < 2 || !parts[0].startsWith("https://")) return false
        if (parts[0] == uploadUrl(ctx) && parts[1] == uploadKey(ctx)) return false
        setUpload(ctx, parts[0], parts[1])
        return true
    }

    @Synchronized
    fun markUploaded(ctx: Context, path: String) {
        val set = prefs(ctx).getStringSet("uploaded", emptySet())!!.toMutableSet()
        set.add(path)
        prefs(ctx).edit().putStringSet("uploaded", set).apply()
    }

    fun isUploaded(ctx: Context, path: String): Boolean =
        prefs(ctx).getStringSet("uploaded", emptySet())!!.contains(path)

    fun uploadedCount(ctx: Context): Int =
        prefs(ctx).getStringSet("uploaded", emptySet())!!.size

    fun setLastUploadResult(ctx: Context, error: String) =
        prefs(ctx).edit().putString("lastUploadError", error).apply()

    fun lastUploadError(ctx: Context): String = prefs(ctx).getString("lastUploadError", "") ?: ""

    const val SETUP_PREFIX = "CRUX現場カメラ設定"

    fun count(ctx: Context, siteId: String, stage: Stage): Int =
        prefs(ctx).getInt("count_${siteId}_${stage.name}", 0)

    @Synchronized
    fun increment(ctx: Context, siteId: String, stage: Stage): Int {
        val n = count(ctx, siteId, stage) + 1
        prefs(ctx).edit().putInt("count_${siteId}_${stage.name}", n).apply()
        return n
    }

    /** 最後に撮った（選んだ）段階。次に開いた時に同じ段階から始める。 */
    fun lastStage(ctx: Context, siteId: String): Stage? {
        val saved = prefs(ctx).getString("stage_$siteId", null)
        return Stage.entries.firstOrNull { it.name == saved }
            ?: Stage.entries.lastOrNull { count(ctx, siteId, it) > 0 }
    }

    fun setLastStage(ctx: Context, siteId: String, stage: Stage) =
        prefs(ctx).edit().putString("stage_$siteId", stage.name).apply()

    fun lastShotAt(ctx: Context, siteId: String): Long = prefs(ctx).getLong("shot_$siteId", 0L)

    fun setLastShotAt(ctx: Context, siteId: String, at: Long) =
        prefs(ctx).edit().putLong("shot_$siteId", at).apply()

    /** 最初の1回だけ true */
    fun once(ctx: Context, name: String): Boolean {
        if (prefs(ctx).getBoolean("once_$name", false)) return false
        prefs(ctx).edit().putBoolean("once_$name", true).apply()
        return true
    }

    /** フォルダ名・ファイル名に使えない文字を除く */
    fun safeName(s: String): String =
        s.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "・").trim().trim('.').take(30)
}
