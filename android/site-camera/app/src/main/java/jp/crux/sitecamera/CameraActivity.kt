package jp.crux.sitecamera

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButtonToggleGroup
import android.util.Size
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class CameraActivity : AppCompatActivity() {

    private lateinit var site: Site
    private lateinit var preview: PreviewView
    private lateinit var addressView: TextView
    private lateinit var countsView: TextView
    private lateinit var thumb: ImageView
    private lateinit var shutter: ImageButton
    private var imageCapture: ImageCapture? = null
    private var locator: Locator? = null
    private lateinit var weather: Weather
    private var stage = Stage.BEFORE
    private val worker = Executors.newSingleThreadExecutor()
    private val sessionShots = mutableListOf<Pair<Stage, Uri>>()
    private var busy = false

    private val orientation by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN) return
                val rot = when (deg) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                imageCapture?.targetRotation = rot
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)
        val s = Store.site(this, intent.getStringExtra("siteId") ?: "")
        if (s == null) { finish(); return }
        site = s

        preview = findViewById(R.id.preview)
        addressView = findViewById(R.id.address)
        countsView = findViewById(R.id.counts)
        thumb = findViewById(R.id.thumb)
        shutter = findViewById(R.id.shutter)
        findViewById<TextView>(R.id.siteName).text = site.name

        val group = findViewById<MaterialButtonToggleGroup>(R.id.stageGroup)
        val ids = mapOf(R.id.stBefore to Stage.BEFORE, R.id.stDuring to Stage.DURING, R.id.stAfter to Stage.AFTER,
            R.id.stM1 to Stage.MONTH1, R.id.stM3 to Stage.MONTH3)
        // 最初に選ぶ段階：施工前がまだなら施工前、あれば施工後
        stage = if (Store.count(this, site.id, Stage.BEFORE) == 0) Stage.BEFORE else Stage.AFTER
        group.check(ids.entries.first { it.value == stage }.key)
        group.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { stage = ids[id] ?: Stage.BEFORE; updateCounts() }
        }

        shutter.setOnClickListener { takePhoto() }
        findViewById<Button>(R.id.btnLine).setOnClickListener { shareToLine() }
        thumb.setOnClickListener { sessionShots.lastOrNull()?.let { openPhoto(it.second) } }

        weather = Weather(this) { locator?.let { updateLocation(it) } }
        locator = Locator(this) { l -> updateLocation(l) }.also { it.start() }
        startCamera()
        updateCounts()
    }

    override fun onResume() { super.onResume(); orientation.enable() }
    override fun onPause() { orientation.disable(); super.onPause() }
    override fun onDestroy() { locator?.stop(); worker.shutdown(); super.onDestroy() }

    private fun updateLocation(l: Locator) {
        val acc = l.location?.let { "（誤差 約${it.accuracy.toInt()}m）" } ?: ""
        l.location?.let { weather.update(it.latitude, it.longitude) }
        val w = weather.text.let { if (it.isBlank()) "" else "\n$it" }
        addressView.text = (l.address.ifBlank { "位置を取得中…" }) + acc + w
    }

    private fun updateCounts() {
        countsView.text = Stage.entries.joinToString("　") {
            val mark = if (it == stage) "▶" else ""
            "$mark${it.label} ${Store.count(this, site.id, it)}枚"
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val selector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(2592, 1944),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build()
            val ic = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setResolutionSelector(selector)
                .build()
            imageCapture = ic
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, ic)
            } catch (e: Exception) {
                Toast.makeText(this, "カメラを開けません：${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        if (busy) return
        busy = true
        shutter.alpha = 0.4f
        val takenAt = Date()
        val st = stage
        val loc = locator?.location
        val address = locator?.address.orEmpty()
        val wx = weather.text
        ic.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val bmp = rotate(image.toBitmap(), image.imageInfo.rotationDegrees)
                    image.close()
                    process(bmp, st, takenAt, loc, address, wx)
                } catch (e: Exception) {
                    image.close()
                    ui { done(); Toast.makeText(this@CameraActivity, "保存に失敗：${e.message}", Toast.LENGTH_LONG).show() }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                ui { done(); Toast.makeText(this@CameraActivity, "撮影に失敗：${exception.message}", Toast.LENGTH_LONG).show() }
            }
        })
    }

    private fun process(bmp: Bitmap, st: Stage, takenAt: Date, loc: android.location.Location?, address: String, wx: String) {
        val n = Store.increment(this, site.id, st)
        val stampTime = SimpleDateFormat("yyyy/MM/dd(E) HH:mm:ss", Locale.JAPAN).format(takenAt)
        val fileTime = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.JAPAN).format(takenAt)
        val coords = if (loc != null)
            String.format(Locale.US, "緯度 %.6f　経度 %.6f　誤差 約%dm", loc.latitude, loc.longitude, loc.accuracy.toInt())
        else "位置情報なし"
        val who = Store.photographer(this)
        val base = String.format(Locale.US, "%s_%s_%02d_%s", site.name, st.label, n, fileTime)
        val desc = "${site.name} ${st.label} $stampTime $address $wx".trim()

        // 1) 元の写真（文字なし・Web用の素材）
        val orig = PhotoSaver.save(this, bmp, site.name, "${st.folder}/元画像", "${base}_元.jpg",
            takenAt, loc, desc, toGallery = false)
        // 2) 日時・住所入りの写真（記録・証拠用）
        val stamped = Stamper.stamp(bmp, stampTime, st, site.name, who, address, coords, wx)
        bmp.recycle()
        val rec = PhotoSaver.save(this, stamped, site.name, st.folder, "$base.jpg",
            takenAt, loc, desc, toGallery = true)
        val small = Bitmap.createScaledBitmap(stamped, 256, 256 * stamped.height / stamped.width, true)
        stamped.recycle()

        UploadWorker.enqueue(this, rec.file, listOf(site.name, st.folder))
        UploadWorker.enqueue(this, orig.file, listOf(site.name, st.folder, "元画像"))

        ui {
            rec.galleryUri?.let { sessionShots.add(st to it) }
                ?: sessionShots.add(st to FileProvider.getUriForFile(this, "$packageName.files", rec.file))
            thumb.setImageBitmap(small)
            updateCounts()
            done()
            Toast.makeText(this, "${st.label} ${n}枚目を保存しました", Toast.LENGTH_SHORT).show()
        }
    }

    private fun done() { busy = false; shutter.alpha = 1f }

    private fun ui(block: () -> Unit) = runOnUiThread(block)

    private fun rotate(src: Bitmap, deg: Int): Bitmap {
        if (deg == 0) return src
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out != src) src.recycle()
        return out
    }

    private fun openPhoto(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
        }
    }

    /** この画面で撮った写真をまとめてLINEに送る（写真に日時・住所が入っているのでLINE経由でも消えない）。 */
    private fun shareToLine() {
        if (sessionShots.isEmpty()) {
            Toast.makeText(this, "まだ写真がありません", Toast.LENGTH_SHORT).show(); return
        }
        val uris = ArrayList(sessionShots.map { it.second })
        val stages = sessionShots.map { it.first.label }.distinct().joinToString("・")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/jpeg"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_TEXT, "【$stages】${site.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val line = "jp.naver.line.android"
        val hasLine = try { packageManager.getPackageInfo(line, 0); true } catch (_: Exception) { false }
        if (hasLine) intent.setPackage(line)
        startActivity(if (hasLine) intent else Intent.createChooser(intent, "送り先を選ぶ"))
    }
}
