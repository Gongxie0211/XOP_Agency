package jp.crux.sitecamera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 写真をアプリ内に保存（送信用）し、スマホのギャラリーにもコピーする。 */
object PhotoSaver {
    const val TMP = ".tmp"

    /** 写真の保存先の空き容量（MB） */
    fun freeMb(ctx: Context): Long =
        (ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES)?.usableSpace ?: 0L) / 1_000_000L

    data class Saved(val file: File, val galleryUri: Uri?)

    fun siteDir(ctx: Context, siteName: String): File =
        File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), siteName).apply { mkdirs() }

    fun save(
        ctx: Context,
        bmp: Bitmap,
        siteName: String,
        subFolder: String,
        fileName: String,
        takenAt: Date,
        loc: Location?,
        description: String,
        toGallery: Boolean,
    ): Saved {
        val dir = File(siteDir(ctx, siteName), subFolder).apply { mkdirs() }
        val file = File(dir, fileName)
        // 途中で切れた写真を「保存済み」にしないよう、書き終えてから正しい名前に変える
        val tmp = File(dir, "$fileName$TMP")
        try {
            val ok = FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (!ok) throw IOException("書き込めません")
            writeExif(tmp, takenAt, loc, description)
            if (!tmp.renameTo(file)) throw IOException("書き込めません")
        } catch (e: IOException) {
            tmp.delete()
            if (freeMb(ctx) < 50) throw IOException("スマホの空き容量が足りません")
            throw e
        }
        val uri = if (toGallery) copyToGallery(ctx, file, "$siteName/$subFolder") else null
        return Saved(file, uri)
    }

    private fun writeExif(file: File, takenAt: Date, loc: Location?, description: String) {
        try {
            val exif = ExifInterface(file.absolutePath)
            val dt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(takenAt)
            val tz = SimpleDateFormat("XXX", Locale.US).format(takenAt)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dt)
            exif.setAttribute(ExifInterface.TAG_DATETIME, dt)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, tz)
            exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "CRUX Site Camera")
            // ImageDescription は ASCII のみのため、日本語は UserComment に入れる
            exif.setAttribute(ExifInterface.TAG_USER_COMMENT, description)
            if (loc != null) {
                exif.setLatLong(loc.latitude, loc.longitude)
                if (loc.hasAltitude()) exif.setAltitude(loc.altitude)
            }
            exif.saveAttributes()
        } catch (_: Exception) {
        }
    }

    private fun copyToGallery(ctx: Context, file: File, relSub: String): Uri? {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/CRUX現場カメラ/" + relSub)
                }
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            uri
        } catch (_: Exception) {
            null
        }
    }
}
