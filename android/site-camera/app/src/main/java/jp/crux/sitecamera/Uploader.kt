package jp.crux.sitecamera

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 写真を Google ドライブへ送る（Google Apps Script の受け口に POST）。
 * 電波がない時は待って、つながったら自動で送る。
 */
class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = Store.uploadUrl(applicationContext)
        if (url.isBlank()) return@withContext Result.retry()
        val path = inputData.getString(KEY_FILE) ?: return@withContext Result.failure()
        val folders = inputData.getStringArray(KEY_FOLDERS) ?: emptyArray()
        val mime = inputData.getString(KEY_MIME) ?: "image/jpeg"
        val file = File(path)
        if (!file.exists()) return@withContext Result.failure()
        if (Store.isUploaded(applicationContext, file.absolutePath)) return@withContext Result.success()

        val body = JSONObject()
            .put("key", Store.uploadKey(applicationContext))
            .put("folders", JSONArray(folders.toList()))
            .put("name", file.name)
            .put("mimeType", mime)
            .put("data", Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
            .toString()

        try {
            val ok = post(url, body)
            Store.setLastUploadResult(applicationContext, if (ok) "" else lastError)
            if (ok) { Store.markUploaded(applicationContext, file.absolutePath); Result.success() } else Result.retry()
        } catch (e: Exception) {
            Store.setLastUploadResult(applicationContext, "通信エラー：${e.javaClass.simpleName} ${e.message ?: ""}")
            Result.retry()
        }
    }

    private var lastError = ""

    /** Apps Script は POST の後に 302 で結果ページへ飛ばすので、自分で追いかける。 */
    private fun post(url: String, body: String): Boolean {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text: String = when (code) {
            in 300..399 -> {
                val loc = conn.getHeaderField("Location") ?: run { lastError = "転送先なし($code)"; return false }
                conn.disconnect()
                if (loc.contains("accounts.google.com")) {
                    lastError = "受け口がログインを求めています（公開設定を「全員」に）"; return false
                }
                val c2 = URL(loc).openConnection() as HttpURLConnection
                c2.readTimeout = 60_000
                if (c2.responseCode != 200) { lastError = "結果の取得に失敗(${c2.responseCode})"; return false }
                c2.inputStream.bufferedReader().use { it.readText() }
            }
            200 -> conn.inputStream.bufferedReader().use { it.readText() }
            else -> { lastError = "受け口の応答 $code"; return false }
        }
        return try {
            val o = JSONObject(text)
            val ok = o.optBoolean("ok", false)
            if (!ok) lastError = "受け口のエラー：" + o.optString("error")
            ok
        } catch (_: Exception) {
            lastError = "受け口の応答が読めません：" + text.take(80).replace("\n", " ")
            false
        }
    }

    companion object {
        const val KEY_FILE = "file"
        const val KEY_FOLDERS = "folders"
        const val KEY_MIME = "mime"
        const val TAG = "upload"

        fun enabled(ctx: Context) = Store.uploadUrl(ctx).isNotBlank()

        private val resender = Executors.newSingleThreadExecutor()
        @Volatile private var resentAt = 0L

        /**
         * まだ送れていないファイルを、やり直しの待ち時間を飛ばしてすぐ送り直す。
         * アプリを開くたびに呼ぶ。送信の途中のものには触らない。
         */
        fun resendAll(context: Context, force: Boolean = false) {
            val ctx = context.applicationContext
            val now = SystemClock.elapsedRealtime()
            if (!force && resentAt != 0L && now - resentAt < 30_000L) return
            resentAt = now
            resender.execute {
                val wm = WorkManager.getInstance(ctx)
                // v0.1.13 までの、名前のない送信予約を片付ける
                if (Store.once(ctx, "uniqueWork")) wm.cancelAllWorkByTag(TAG).result.get()
                val root = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: return@execute
                root.walkTopDown().filter { it.isFile && !it.name.endsWith(PhotoSaver.TMP) }.forEach { f ->
                    if (Store.isUploaded(ctx, f.absolutePath)) return@forEach
                    val running = wm.getWorkInfosForUniqueWork(workName(f)).get()
                        .any { it.state == WorkInfo.State.RUNNING }
                    if (running) return@forEach
                    val rel = f.parentFile!!.relativeTo(root).invariantSeparatorsPath
                    val folders = rel.split("/").filter { it.isNotBlank() }
                    val mime = if (f.name.endsWith(".txt")) "text/plain" else "image/jpeg"
                    enqueue(ctx, f, folders, mime)
                }
            }
        }

        private fun workName(f: File) = "upload:" + f.absolutePath

        /** 設定前に撮った写真も、設定後にまとめて送れるよう、常に予約しておく。 */
        fun enqueue(ctx: Context, file: File, folders: List<String>, mime: String = "image/jpeg") {
            val req = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(
                    KEY_FILE to file.absolutePath,
                    KEY_FOLDERS to folders.toTypedArray(),
                    KEY_MIME to mime,
                ))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(workName(file), ExistingWorkPolicy.REPLACE, req)
        }
    }
}
