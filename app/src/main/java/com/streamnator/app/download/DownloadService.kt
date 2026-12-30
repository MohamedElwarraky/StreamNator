package com.streamnator.app.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.streamnator.app.data.network.ApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.io.IOException

/** Downloads the queue one file at a time, because providers limit simultaneous connections. */
class DownloadService : Service() {
    private class Refused(message: String) : IOException(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var lastStartId = 0
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StreamNator:download")
        wakeLock.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        startForeground(NOTIFICATION, notification(Downloads.next()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (job?.isActive != true) job = scope.launch { run() }
        return START_NOT_STICKY
    }

    private suspend fun run() {
        while (true) {
            val item = Downloads.next() ?: break
            wakeLock.acquire(WAKE_MS)
            item.startedAt = SystemClock.elapsedRealtime()
            item.resetSpeed()
            // Independent of the transfer, so a stalled connection shows its speed falling
            val ticker = scope.launch {
                while (true) {
                    delay(1000)
                    item.measureSpeed()
                    showProgress(item)
                }
            }
            try {
                process(item)
            } finally {
                ticker.cancel()
            }
        }
        wakeLock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private suspend fun process(item: Download) {
        item.state = DownloadState.RUNNING
        showProgress(item)
        var attempt = 0
        while (true) {
            val before = item.done
            val error = withContext(Dispatchers.IO) {
                try {
                    transfer(item)
                    null
                } catch (e: Exception) { // Storage providers also throw unchecked exceptions
                    Log.w("Downloads", "Transfer failed: ${e.javaClass.simpleName}")
                    e
                }
            }
            if (item.cancelled) {
                withContext(Dispatchers.IO) { Downloads.deletePart(item) }
                return
            }
            if (error == null) {
                Downloads.finished(item)
                return
            }
            if (item.done > before) attempt = 0
            if (error !is IOException || error is Refused || isFull(error) || ++attempt >= ATTEMPTS) {
                item.error = when {
                    isFull(error) -> "Storage is full"
                    error is Refused -> error.message.orEmpty()
                    error is IOException -> "Connection or storage error"
                    else -> "Download folder unavailable"
                }
                item.state = DownloadState.FAILED
                Downloads.queueChanged()
                return
            }
            delay(RETRY_MS * attempt.coerceAtLeast(1))
            if (item.cancelled) {
                withContext(Dispatchers.IO) { Downloads.deletePart(item) }
                return
            }
        }
    }

    private fun isFull(e: Exception) = generateSequence<Throwable>(e) { it.cause }
        .any { it.message.orEmpty().contains("ENOSPC") }

    /** Continues a partial file when the server supports it. */
    private fun transfer(item: Download) {
        val storage = Downloads.storage() ?: throw Refused("Choose a download folder")
        Downloads.claim(storage, item)
        Downloads.queueChanged()
        if (storage.find(item.folder, item.fileName) != null) return // Already downloaded
        val part = storage.findOrCreate(item.folder, item.partName)
        var start = part.size
        val request = Request.Builder().url(item.url).header("Accept-Encoding", "identity")
        if (start > 0) request.header("Range", "bytes=$start-")
        val newCall = ApiClient.createOkHttpClient(item.agent).newCall(request.build())
        call = newCall
        if (item.cancelled) return
        newCall.execute().use { response ->
            if (response.code == 416 && start > 0) {
                val size = response.header("Content-Range").orEmpty().substringAfter('/').toLongOrNull()
                if (size == start) {
                    storage.rename(part.uri, item.fileName)
                    return
                }
                storage.delete(part.uri)
                throw IOException("Partial file did not match")
            }
            if (!response.isSuccessful) throw Refused("Server refused: HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty response")
            if (body.contentType()?.type == "text") throw Refused("The server did not return a video")
            if (response.code != 206) start = 0
            item.done = start
            item.total = if (body.contentLength() >= 0) start + body.contentLength() else -1
            item.resetSpeed()
            val output = contentResolver.openOutputStream(part.uri, if (start > 0) "wa" else "wt")
                ?: throw IOException("Could not write to the folder")
            output.use {
                val input = body.byteStream()
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    if (item.cancelled) return
                    val count = input.read(buffer)
                    if (count < 0) break
                    it.write(buffer, 0, count)
                    item.done += count
                }
            }
            if (item.done == 0L || (item.total >= 0 && item.done != item.total)) throw IOException("Incomplete")
        }
        storage.rename(part.uri, item.fileName)
    }

    private fun showProgress(item: Download) {
        Downloads.changed.postValue(Unit)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(item))
    }

    private fun notification(item: Download?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, DownloadsActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val total = item?.total ?: -1
        val percent = if (item != null && total > 0) (item.done * 100 / total).toInt() else 0
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(item?.title ?: "Downloads")
            .setContentText(item?.let { "${Downloads.sizeText(it)}  -  ${Downloads.speedText(it)}" })
            .setSubText("${Downloads.queue.count { it.state != DownloadState.FAILED }} in queue")
            .setProgress(100, percent, total <= 0)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        call?.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION = 7
        private const val ATTEMPTS = 4
        private const val RETRY_MS = 5000L
        private const val WAKE_MS = 6 * 60 * 60 * 1000L
        @Volatile private var call: Call? = null

        /** Interrupts a blocked read; the item must already be marked as cancelled. */
        fun stopTransfer(item: Download) {
            if (item.cancelled) Thread { call?.cancel() }.start()
        }
    }
}

