package jp.crux.sitecamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import android.util.Size
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class CameraActivity : AppCompatActivity() {

    private lateinit var site: Site
    private lateinit var preview: PreviewView
    private lateinit var addressView: TextView
    private lateinit var weatherText: TextView
    private lateinit var weatherBox: View
    private lateinit var thumb: ImageView
    private lateinit var shutter: ImageButton
    private var imageCapture: ImageCapture? = null
    private var locator: Locator? = null
    private lateinit var weather: Weather
    private lateinit var stageChip: TextView
    private lateinit var overlay: ImageView
    private lateinit var btnOverlay: MaterialButton
    private lateinit var btnZoom: MaterialButton
    private lateinit var btnTorch: MaterialButton
    private lateinit var buttons: Map<Stage, MaterialButton>
    private var camera: Camera? = null
    private var stage = Stage.BEFORE
    private var beforePhotos = emptyList<File>()
    private var overlayIndex = -1          // -1 は重ねない
    private var rotation = Surface.ROTATION_0
    private val saving = AtomicInteger(0)  // 保存の途中の枚数
    private val capturer = Executors.newSingleThreadExecutor()
    private val sessionShots = mutableListOf<Pair<Stage, Uri>>()
    private var busy = false               // シャッターを押してから、カメラが写し終えるまで

    private val holdBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = toast("撮影中です。少し待ってください")
    }
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else cameraDenied()
    }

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
                if (rot != rotation) { rotation = rot; if (overlayIndex >= 0) showOverlay() }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContentView(R.layout.activity_camera)
        findViewById<View>(R.id.root).padForSystemBars()
        onBackPressedDispatcher.addCallback(this, holdBack)
        val s = Store.site(this, intent.getStringExtra("siteId") ?: "")
        if (s == null) { finish(); return }
        site = s

        preview = findViewById(R.id.preview)
        addressView = findViewById(R.id.address)
        weatherText = findViewById(R.id.weatherText)
        weatherBox = findViewById(R.id.weatherBox)
        stageChip = findViewById(R.id.stageChip)
        overlay = findViewById(R.id.overlay)
        btnOverlay = findViewById(R.id.btnOverlay)
        btnZoom = findViewById(R.id.btnZoom)
        btnTorch = findViewById(R.id.btnTorch)
        thumb = findViewById(R.id.thumb)
        shutter = findViewById(R.id.shutter)
        findViewById<TextView>(R.id.siteName).text = site.name

        buttons = mapOf(Stage.BEFORE to R.id.stBefore, Stage.DURING to R.id.stDuring,
            Stage.AFTER to R.id.stAfter, Stage.MONTH1 to R.id.stM1, Stage.MONTH3 to R.id.stM3)
            .mapValues { findViewById<MaterialButton>(it.value) }
        buttons.forEach { (st, b) -> b.setOnClickListener { selectStage(st) } }
        // 前に撮った時と同じ段階から始める。日があいた現場では、まちがえないよう一度だけ選んでもらう
        selectStage(Store.lastStage(this, site.id) ?: Stage.BEFORE)
        val last = Store.lastShotAt(this, site.id)
        if (savedInstanceState == null && last > 0 && System.currentTimeMillis() - last > 14 * 86_400_000L) askStage()

        btnOverlay.setOnClickListener { nextOverlay() }
        btnZoom.setOnClickListener { nextZoom() }
        btnTorch.setOnClickListener { toggleTorch() }
        setUpTouch()

        shutter.setOnClickListener { takePhoto() }
        findViewById<Button>(R.id.btnLine).setOnClickListener { shareToLine() }
        thumb.setOnClickListener { sessionShots.lastOrNull()?.let { openPhoto(it.second) } }

        weather = Weather(this) { locator?.let { updateLocation(it) } }
        locator = Locator(this) { l -> updateLocation(l) }.also { it.start() }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else askCamera.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() { super.onResume(); orientation.enable() }
    override fun onPause() { orientation.disable(); super.onPause() }
    override fun onDestroy() { locator?.stop(); if (::weather.isInitialized) weather.close(); capturer.shutdown(); super.onDestroy() }

    private fun updateLocation(l: Locator) {
        val loc = l.location
        if (loc != null) weather.update(loc.latitude, loc.longitude)
        val ready = l.address.isNotBlank()
        addressView.text = when {
            loc == null -> "位置を取得中…"
            l.inaccurate -> "位置の誤差が大きいです（約${loc.accuracy.toInt()}m）。空の見える所で少し待ってください"
            !ready -> "住所を調べています…（誤差 約${loc.accuracy.toInt()}m）"
            else -> "${l.address}（誤差 約${loc.accuracy.toInt()}m）"
        }
        addressView.setTextColor(if (ready) Color.WHITE else 0xFFFFD54F.toInt())

        val w = weather.current(loc)
        weatherText.text = w?.values.orEmpty()
        weatherBox.visibility = if (w?.kind == null) View.GONE else View.VISIBLE
        w?.kind?.let { kind ->
            findViewById<ImageView>(R.id.weatherIcon).setImageBitmap(
                WeatherIcon.bitmap(kind, w.night, (52 * resources.displayMetrics.density).toInt()))
            findViewById<TextView>(R.id.weatherLabel).text = kind.label
        }
    }

    private fun selectStage(st: Stage) {
        stage = st
        Store.setLastStage(this, site.id, st)
        val d = resources.displayMetrics.density
        buttons.forEach { (s, b) ->
            val on = s == st
            b.backgroundTintList = ColorStateList.valueOf(if (on) s.color else 0xFF1F1F1F.toInt())
            b.setTextColor(if (on) s.textColor else Color.WHITE)
            b.strokeColor = ColorStateList.valueOf(if (on) Color.WHITE else 0xFFBDBDBD.toInt())
            b.strokeWidth = ((if (on) 3 else 1) * d).toInt()
            b.isSelected = on
        }
        stageChip.background = GradientDrawable().apply {
            setColor(st.color); cornerRadius = 8 * d; setStroke((2 * d).toInt(), Color.BLACK)
        }
        stageChip.setTextColor(st.textColor)
        updateCounts()
        if (st == Stage.BEFORE) hideOverlay()
        beforePhotos = File(PhotoSaver.siteDir(this, site.name), "${Stage.BEFORE.folder}/元画像")
            .listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name }.orEmpty()
        updateOverlayButton()
    }

    private fun askStage() {
        val items = Stage.entries.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("今日はどの写真ですか？")
            .setItems(items) { _, i -> selectStage(Stage.entries[i]) }
            .setCancelable(false)
            .show()
    }

    private fun updateCounts() {
        stageChip.text = "${stage.label}　${Store.count(this, site.id, stage)}枚"
    }

    // ---- 施工前の写真を重ねて、同じ角度で撮る ----

    private fun updateOverlayButton() {
        btnOverlay.visibility = if (stage != Stage.BEFORE && beforePhotos.isNotEmpty()) View.VISIBLE else View.GONE
        btnOverlay.text = if (overlayIndex < 0) "前の写真" else "前の写真 ${overlayIndex + 1}/${beforePhotos.size}"
    }

    private fun nextOverlay() {
        overlayIndex = if (overlayIndex + 1 >= beforePhotos.size) -1 else overlayIndex + 1
        if (overlayIndex < 0) hideOverlay() else showOverlay()
        updateOverlayButton()
    }

    private fun hideOverlay() {
        overlayIndex = -1
        overlay.visibility = View.GONE
        overlay.setImageDrawable(null)
    }

    private fun showOverlay() {
        val f = beforePhotos.getOrNull(overlayIndex) ?: return
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 2 }) ?: return
        // 画面は縦のまま動かないので、横向きの写真は、スマホを横に持った向きに合わせて回す
        val deg = if (bmp.width <= bmp.height) 0 else if (rotation == Surface.ROTATION_270) 270 else 90
        overlay.setImageBitmap(rotate(bmp, deg))
        overlay.visibility = View.VISIBLE
    }

    // ---- ライト・ズーム・ピント ----

    private fun toggleTorch() {
        val c = camera ?: return
        c.cameraControl.enableTorch(c.cameraInfo.torchState.value != TorchState.ON)
    }

    private fun nextZoom() {
        val c = camera ?: return
        val z = c.cameraInfo.zoomState.value ?: return
        val steps = listOf(z.minZoomRatio, 1f, 2f).filter { it in z.minZoomRatio..z.maxZoomRatio }.distinct().sorted()
        val next = steps.firstOrNull { it > z.zoomRatio + 0.05f } ?: steps.first()
        c.cameraControl.setZoomRatio(next)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setUpTouch() {
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val c = camera ?: return false
                val z = c.cameraInfo.zoomState.value ?: return false
                c.cameraControl.setZoomRatio((z.zoomRatio * d.scaleFactor).coerceIn(z.minZoomRatio, z.maxZoomRatio))
                return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val point = preview.meteringPointFactory.createPoint(e.x, e.y)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                return true
            }
        })
        preview.setOnTouchListener { _, e -> pinch.onTouchEvent(e); if (!pinch.isInProgress) tap.onTouchEvent(e); true }
    }

    /** 手袋でも撮れるように、音量ボタンでもシャッターを切る。 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.repeatCount == 0) takePhoto()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun cameraDenied() {
        AlertDialog.Builder(this)
            .setTitle("カメラが使えません")
            .setMessage("設定の「権限」で、カメラを「許可」にしてください。")
            .setPositiveButton("設定を開く") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                finish()
            }
            .setNegativeButton("戻る") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val same43 = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
            val pv = Preview.Builder().setResolutionSelector(same43).build().also { it.setSurfaceProvider(preview.surfaceProvider) }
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
                val cam = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, ic)
                camera = cam
                btnTorch.visibility = if (cam.cameraInfo.hasFlashUnit()) View.VISIBLE else View.GONE
                cam.cameraInfo.torchState.observe(this) {
                    btnTorch.text = if (it == TorchState.ON) "ライト 点灯" else "ライト"
                }
                cam.cameraInfo.zoomState.observe(this) {
                    btnZoom.text = String.format(Locale.US, "%.1f倍", it.zoomRatio).replace(".0", "")
                }
            } catch (e: Exception) {
                Toast.makeText(this, "カメラを開けません：${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        if (busy) return
        if (saving.get() >= 3) { toast("保存しています。少し待ってください"); return }
        busy = true
        holdBack.isEnabled = true
        shutter.alpha = 0.4f
        val takenAt = Date()
        val st = stage
        val l = locator
        val loc = l?.location
        val address = when {
            loc == null -> "（取得できませんでした）"
            l.inaccurate -> "（位置の誤差が大きいため未確定）"
            else -> l.address.ifBlank { "（取得できませんでした）" }
        }
        val stale = l?.staleMinutes ?: 0
        val wx = weather.current(loc)
        ic.takePicture(capturer, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bmp = try {
                    image.use { rotate(it.toBitmap(), it.imageInfo.rotationDegrees) }
                } catch (e: Throwable) {
                    ui { done(); failed("撮影できませんでした：${e.message}\nこの写真は撮り直してください。") }
                    return
                }
                saving.incrementAndGet()
                ui { captured() } // 保存は裏で続け、次の1枚をすぐ撮れるようにする
                saver.execute {
                    try {
                        process(bmp, st, takenAt, loc, stale, address, wx)
                    } catch (e: Exception) {
                        ui { failed("保存できませんでした：${e.message}\nこの写真は撮り直してください。") }
                    } catch (e: OutOfMemoryError) {
                        ui { failed("メモリ不足で保存できませんでした。\nこの写真は撮り直してください。") }
                    } finally {
                        saving.decrementAndGet()
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                ui { done(); failed("撮影できませんでした：${exception.message}") }
            }
        })
    }

    private fun process(bmp: Bitmap, st: Stage, takenAt: Date, loc: android.location.Location?,
                        stale: Int, address: String, wx: WeatherInfo?) {
        val n = Store.increment(this, site.id, st)
        val stampTime = SimpleDateFormat("yyyy/MM/dd(E) HH:mm:ss", Locale.JAPAN).format(takenAt)
        val fileTime = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.JAPAN).format(takenAt)
        val coords = if (loc != null)
            String.format(Locale.US, "緯度 %.6f　経度 %.6f　誤差 約%dm", loc.latitude, loc.longitude, loc.accuracy.toInt()) +
                if (stale > 0) "（${stale}分前の位置）" else ""
        else "位置情報なし"
        val who = Store.photographer(this)
        val base = String.format(Locale.US, "%s_%s_%02d_%s", site.name, st.label, n, fileTime)
        val desc = "${site.name} ${st.label} $stampTime $address ${wx?.summary.orEmpty()}".trim()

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

        Store.setLastShotAt(this, site.id, takenAt.time)
        ui {
            rec.galleryUri?.let { sessionShots.add(st to it) }
                ?: sessionShots.add(st to FileProvider.getUriForFile(this, "$packageName.files", rec.file))
            thumb.setImageBitmap(small)
            updateCounts()
            toast("${st.label} ${n}枚目を保存しました")
        }
    }

    private fun done() { busy = false; holdBack.isEnabled = false; shutter.alpha = 1f }

    /** 写し終えた合図（画面が白く光り、ふるえる） */
    private fun captured() {
        done()
        shutter.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        findViewById<View>(R.id.flash).apply { alpha = 0.8f; animate().alpha(0f).setDuration(200).start() }
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    /** 失敗は見落とすと写真がなくなるので、閉じるまで消えない形で知らせる。 */
    private fun failed(text: String) {
        if (isFinishing || isDestroyed) { Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show(); return }
        AlertDialog.Builder(this).setTitle("！写真が残っていません").setMessage(text).setPositiveButton("OK", null).show()
    }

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

    private companion object {
        /** 画面を閉じても、撮った写真の保存を最後まで続けるため、画面とは別に持つ */
        val saver: ExecutorService = Executors.newSingleThreadExecutor()
    }
}
