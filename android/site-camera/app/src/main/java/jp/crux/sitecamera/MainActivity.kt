package jp.crux.sitecamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var upload: TextView
    private var locator: Locator? = null
    private var pendingUploads = 0

    private val askPerms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { startLocator() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForSystemBars()
        list = findViewById(R.id.siteList)
        status = findViewById(R.id.status)
        upload = findViewById(R.id.upload)
        upload.setOnClickListener { showUploadDetail() }

        findViewById<Button>(R.id.btnNewSite).setOnClickListener { newSiteDialog() }
        findViewById<Button>(R.id.btnName).setOnClickListener { nameDialog() }

        list.setOnItemClickListener { _, _, pos, _ ->
            val site = Store.sites(this)[pos]
            startActivity(Intent(this, CameraActivity::class.java).putExtra("siteId", site.id))
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val site = Store.sites(this)[pos]
            AlertDialog.Builder(this)
                .setTitle(site.name)
                .setMessage("この現場を一覧から消しますか？（撮った写真は消えません）")
                .setPositiveButton("消す") { _, _ -> Store.removeSite(this, site.id); refresh() }
                .setNegativeButton("やめる", null)
                .show()
            true
        }

        WorkManager.getInstance(this).getWorkInfosByTagLiveData(UploadWorker.TAG).observe(this) { infos ->
            pendingUploads = infos.count { !it.state.isFinished }
            refreshStatus()
        }

        var need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION)
        // 古いAndroid（9以前）は、ギャラリーへのコピーに許可が要る
        if (Build.VERSION.SDK_INT <= 28) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (need.any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }) {
            askPerms.launch(need)
        } else startLocator()

        if (Store.photographer(this).isBlank()) nameDialog()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // 待たされている送信（失敗のやり直し待ちなど）を、開くたびにすぐ送り直す
        if (UploadWorker.enabled(this)) UploadWorker.resendAll(this)
        startLocator()
    }

    /** LINEでもらった「CRUX現場カメラ設定 …」をコピーしてから開くと、送信先が自動で設定される。 */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || BuildConfig.UPLOAD_URL.isNotBlank()) return // 送信先が入った版では読まない
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
            if (Store.applySetupText(this, text)) {
                Toast.makeText(this, "Googleドライブへの自動送信を設定しました", Toast.LENGTH_LONG).show()
                UploadWorker.resendAll(this, force = true)
                refreshStatus()
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        locator?.stop()
        super.onDestroy()
    }

    private fun startLocator() {
        if (locator != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) return
        locator = Locator(this) { }.also { it.start() }
    }

    private fun refresh() {
        val sites = Store.sites(this)
        val rows = sites.map { s ->
            val counts = Stage.entries.map { it to Store.count(this, s.id, it) }.filter { it.second > 0 }
                .joinToString("・") { "${it.first.label}${it.second}枚" }.ifBlank { "写真なし" }
            SpannableString("${s.name}\n${s.customer.ifBlank { "（お客様名なし）" }}\n$counts").apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, s.name.length, 0)
                setSpan(RelativeSizeSpan(1.15f), 0, s.name.length, 0)
            }
        }
        list.adapter = ArrayAdapter<CharSequence>(this, android.R.layout.simple_list_item_1, rows)
        refreshStatus()
    }

    private fun refreshStatus() {
        status.text = "撮影者：" + Store.photographer(this).ifBlank { "未設定" }
        val failed = Store.lastUploadError(this).isNotBlank() && pendingUploads > 0
        val sent = Store.uploadedCount(this)
        val free = PhotoSaver.freeMb(this)
        val (text, fg, bg) = when {
            free < 500 -> Triple("！スマホの空きが少なくなっています（残り ${free}MB）", Color.WHITE, RED)
            !UploadWorker.enabled(this) -> Triple("！写真の送信先が未設定です", Color.WHITE, RED)
            failed -> Triple("！送信できていません ${pendingUploads}件（押すと理由）", Color.WHITE, RED)
            pendingUploads > 0 -> Triple("… Googleドライブへ送信待ち ${pendingUploads}件", 0xFF8A4B00.toInt(), 0)
            else -> Triple("✓ Googleドライブへ送信OK（送信済み ${sent}件）", 0xFF1B5E20.toInt(), 0)
        }
        upload.text = text
        upload.setTextColor(fg)
        upload.setBackgroundColor(bg)
        val p = if (bg == 0) 0 else (10 * resources.displayMetrics.density).toInt()
        upload.setPadding(p, p, p, p)
    }

    private fun showUploadDetail() {
        val err = Store.lastUploadError(this)
        if (err.isBlank()) return
        AlertDialog.Builder(this)
            .setTitle("送信できなかった理由")
            .setMessage("$err\n\n写真はスマホに残っています。電波のよい所でアプリを開くと、自動で送り直します。続く時は、この画面の写真を宮脇さんに送ってください。")
            .setPositiveButton("今すぐ送り直す") { _, _ -> UploadWorker.resendAll(this, force = true) }
            .setNegativeButton("閉じる", null)
            .show()
    }

    private fun nameDialog() {
        val input = EditText(this).apply {
            setText(Store.photographer(this@MainActivity))
            hint = "例：小林"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle("撮影者の名前")
            .setView(pad(input))
            .setPositiveButton("OK") { _, _ ->
                Store.setPhotographer(this, input.text.toString().trim()); refreshStatus()
            }
            .show()
    }

    private fun newSiteDialog() {
        val loc = locator
        val today = SimpleDateFormat("yyyyMMdd", Locale.JAPAN).format(Date())
        val place = loc?.place.orEmpty()

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun field(label: String, value: String, hint: String): EditText {
            box.addView(TextView(this).apply { text = label; setPadding(0, 18, 0, 0) })
            return EditText(this).apply { setText(value); this.hint = hint }.also { box.addView(it) }
        }
        val eCustomer = field("お客様名", "", "例：田中様")
        val ePlace = field("地名（現場名に使います）", place, "例：田無")
        val eAddr = field("住所（自動で入ります。違えば直してください）", loc?.address.orEmpty(), "住所")
        val eMemo = field("施工箇所・メモ（なくても可）", "", "例：1階通路、北側屋根")
        val cWeb = CheckBox(this).apply { text = "Webに施工例として載せてよい（お客様OK済み）" }
        box.addView(cWeb)

        AlertDialog.Builder(this)
            .setTitle("新しい現場")
            .setView(pad(box))
            .setPositiveButton("作る") { _, _ ->
                val p = Store.safeName(ePlace.text.toString()).ifBlank { "現場" }
                var name = "${today}_$p"
                val existing = Store.sites(this).map { it.name }.toSet()
                var i = 2
                while (name in existing) { name = "${today}_${p}_$i"; i++ }
                val site = Site(
                    id = UUID.randomUUID().toString(),
                    name = name,
                    customer = eCustomer.text.toString().trim(),
                    address = eAddr.text.toString().trim(),
                    lat = loc?.location?.latitude ?: 0.0,
                    lng = loc?.location?.longitude ?: 0.0,
                    webOk = cWeb.isChecked,
                    memo = eMemo.text.toString().trim(),
                    createdAt = System.currentTimeMillis(),
                )
                Store.addSite(this, site)
                writeSiteCard(site)
                refresh()
                startActivity(Intent(this, CameraActivity::class.java).putExtra("siteId", site.id))
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** 現場カード（お客様名などの文字情報）をテキストで保存し、ドライブにも送る。 */
    private fun writeSiteCard(site: Site) {
        val map = if (site.lat != 0.0) "https://www.google.com/maps?q=${site.lat},${site.lng}" else ""
        val text = buildString {
            appendLine("【現場】${site.name}")
            appendLine("お客様：${site.customer}")
            appendLine("住所：${site.address}")
            appendLine("地図：$map")
            appendLine("施工箇所・メモ：${site.memo}")
            appendLine("担当：${Store.photographer(this@MainActivity)}")
            appendLine("Web掲載：${if (site.webOk) "OK" else "未確認"}")
            appendLine("登録：${SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN).format(Date(site.createdAt))}")
        }
        val f = File(PhotoSaver.siteDir(this, site.name), "00_現場カード_${site.id.take(4)}.txt")
        f.writeText(text)
        UploadWorker.enqueue(this, f, listOf(site.name), "text/plain")
        Toast.makeText(this, "現場「${site.name}」を作りました", Toast.LENGTH_SHORT).show()
    }

    private fun pad(v: android.view.View) = LinearLayout(this).apply {
        setPadding(48, 16, 48, 0)
        addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private companion object {
        val RED = 0xFFB3261E.toInt()
    }
}
