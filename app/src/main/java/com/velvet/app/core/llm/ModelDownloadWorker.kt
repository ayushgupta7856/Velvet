package com.velvet.app.core.llm

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.velvet.app.R
import com.velvet.app.core.relationship.Notifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Resumable model download running as a foreground service. Bytes go to <file>.part and are
 * resumed with an HTTP Range request after pause, app kill or network loss. The finished file
 * is checked against its SHA-256 (when the catalog has one) before it is moved into place.
 */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground(0, 0)

    private fun foreground(done: Long, total: Long): ForegroundInfo {
        Notifications.ensureChannels(applicationContext)
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        val n = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Downloading AI model")
            .setContentText(if (total > 0) "$pct% · ${done / 1_048_576} / ${total / 1_048_576} MB" else "Starting…")
            .setProgress(100, pct, total <= 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(NOTIF_ID, n)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString(KEY_URL) ?: return@withContext fail("No URL")
        val target = File(inputData.getString(KEY_FILE) ?: return@withContext fail("No file"))
        val sha = inputData.getString(KEY_SHA).orEmpty().lowercase()
        val part = File(target.absolutePath + ".part")
        runCatching { setForeground(foreground(part.length(), inputData.getLong(KEY_SIZE, 0))) }

        try {
            var existing = if (part.exists()) part.length() else 0L
            var conn = open(url, existing)
            var code = conn.responseCode
            if (code == 416) { // already complete
                conn.disconnect()
            } else {
                if (code == 200 && existing > 0) { // server ignored Range: restart
                    existing = 0
                    part.delete()
                }
                if (code != 200 && code != 206) return@withContext retryOrFail("HTTP $code")
                val total = existing + conn.contentLengthLong.coerceAtLeast(0)
                RandomAccessFile(part, "rw").use { raf ->
                    raf.seek(existing)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(1 shl 16)
                        var done = existing
                        var lastReport = 0L
                        while (true) {
                            if (isStopped) return@withContext Result.failure(workDataOf(KEY_ERROR to "Paused", KEY_DONE to done, KEY_TOTAL to total))
                            val n = input.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 700) {
                                lastReport = now
                                setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
                                runCatching { setForeground(foreground(done, total)) }
                            }
                        }
                    }
                }
                conn.disconnect()
            }

            if (sha.isNotEmpty()) {
                setProgress(workDataOf(KEY_DONE to part.length(), KEY_TOTAL to part.length(), KEY_ERROR to "Verifying…"))
                val actual = sha256(part)
                if (actual != sha) {
                    part.delete()
                    return@withContext fail("Checksum mismatch, file deleted. Please download again.")
                }
            }
            val archiveDir = inputData.getString(KEY_ARCHIVE_DIR).orEmpty()
            if (archiveDir.isNotEmpty()) {
                setProgress(workDataOf(KEY_DONE to part.length(), KEY_TOTAL to part.length(), KEY_ERROR to "Unpacking…"))
                val ok = runCatching { ArchiveUtil.extractTarBz2(part, File(archiveDir)) }.isSuccess
                part.delete()
                return@withContext if (ok) Result.success(workDataOf(KEY_DONE to 1L, KEY_TOTAL to 1L))
                else fail("Could not unpack the download. Please try again.")
            }
            if (!isGguf(part) && !target.name.endsWith(".safetensors")) {
                part.delete()
                return@withContext fail("Downloaded file is not a model file. Check the model URL.")
            }
            target.delete()
            if (!part.renameTo(target)) return@withContext fail("Could not save the model file")
            Result.success(workDataOf(KEY_DONE to target.length(), KEY_TOTAL to target.length()))
        } catch (e: Exception) {
            retryOrFail(e.message ?: "Network error")
        }
    }

    private fun open(url: String, from: Long): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Velvet-Android")
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        return c
    }

    private fun isGguf(f: File) = runCatching {
        f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b) == "GGUF" }
    }.getOrDefault(false)

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fail(msg: String) = Result.failure(workDataOf(KEY_ERROR to msg))
    private fun retryOrFail(msg: String) = if (runAttemptCount < 8) Result.retry() else fail(msg)

    companion object {
        const val TAG = "model-download"
        const val NOTIF_ID = 4201
        const val KEY_ID = "id"
        const val KEY_URL = "url"
        const val KEY_FILE = "file"
        const val KEY_SHA = "sha"
        const val KEY_SIZE = "size"
        const val KEY_ARCHIVE_DIR = "archive_dir"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"
    }
}
