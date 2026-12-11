package jp.crux.sitecamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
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
    private var locator: Locator? = null
    private var pendingUploads = 0

    private val askPerms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { startLocator() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.siteList)
        status = findViewById(R.id.status)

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

        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION)
        if (need.any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }) {
            askPerms.launch(need)
        } else startLocator()

        if (Store.photographer(this).isBlank()) nameDialog()

        // 待たされている送信（設定前の写真・失敗のやり直し待ち）を、開いたときにすぐ送り直す
        if (UploadWorker.enabled(this)) UploadWorker.resendAll(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    /** LINEでもらった「CRUX現場カメラ設定 …」をコピーしてから開くと、送信先が自動で設定される。 */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
            if (Store.applySetupText(this, text)) {
                Toast.makeText(this, "Googleドライブへの自動送信を設定しました", Toast.LENGTH_LONG).show()
                UploadWorker.resendAll(this)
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
            val c = Stage.entries.joinToString("・") { "${it.label}${Store.count(this, s.id, it)}" }
            "${s.name}\n${s.customer.ifBlank { "（お客様名なし）" }}　$c"
        }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        refreshStatus()
    }

    private fun refreshStatus() {
        val who = Store.photographer(this).ifBlank { "未設定" }
        val dest = if (UploadWorker.enabled(this)) {
            (if (pendingUploads > 0) "Googleドライブへ送信待ち ${pendingUploads}件" else "Googleドライブへ自動送信：OK") +
                "（送信済み ${Store.uploadedCount(this)}件）"
        } else "自動送信：未設定（設定の文字をコピーしてからアプリを開くと設定されます）" +
            if (pendingUploads > 0) "\n送信待ち ${pendingUploads}件（設定後に自動で送ります）" else ""
        val err = Store.lastUploadError(this).let { if (it.isBlank()) "" else "\n最後の送信失敗：$it" }
        status.text = "撮影者：$who\n$dest$err"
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
                val p = ePlace.text.toString().trim().ifBlank { "現場" }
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
        val f = File(PhotoSaver.siteDir(this, site.name), "00_現場カード.txt")
        f.writeText(text)
        UploadWorker.enqueue(this, f, listOf(site.name), "text/plain")
        Toast.makeText(this, "現場「${site.name}」を作りました", Toast.LENGTH_SHORT).show()
    }

    private fun pad(v: android.view.View) = LinearLayout(this).apply {
        setPadding(48, 16, 48, 0)
        addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
    }
}
