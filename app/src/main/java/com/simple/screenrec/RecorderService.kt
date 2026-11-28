package com.simple.screenrec

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class RecorderService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var muxerStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopRec()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null || running) return START_NOT_STICKY
        startForegroundNotification()
        try {
            startRec(
                intent.getIntExtra("code", 0),
                @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>("data")!!,
                intent.getIntExtra("fps", 60),
                intent.getBooleanExtra("land", true)
            )
        } catch (e: Exception) {
            stopRec()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("rec", "Запись", NotificationManager.IMPORTANCE_LOW)
        )
        val pi = PendingIntent.getService(
            this, 0, Intent(this, RecorderService::class.java).setAction("STOP"),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, "rec")
            .setContentTitle("Идёт запись экрана")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_pause), "СТОП", pi
                ).build()
            )
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun createCodec(w: Int, h: Int, fps: Int): MediaCodec {
        val bitrate = when { fps >= 120 -> 32_000_000; fps >= 90 -> 28_000_000; else -> 24_000_000 }
        for (mime in arrayOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)) {
            var c: MediaCodec? = null
            try {
                val f = MediaFormat.createVideoFormat(mime, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                }
                c = MediaCodec.createEncoderByType(mime)
                c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return c
            } catch (e: Exception) {
                try { c?.release() } catch (_: Exception) {}
            }
        }
        throw IllegalStateException("No encoder")
    }

    private fun startRec(code: Int, data: Intent, fps: Int, land: Boolean) {
        val b = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val shortS = 1080
        val longS = ((max(b.width(), b.height()).toFloat() * shortS / min(b.width(), b.height()))
            .roundToInt() / 16) * 16
        val w = if (land) longS else shortS
        val h = if (land) shortS else longS

        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "rec_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ScreenRec")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
        pfd = contentResolver.openFileDescriptor(uri!!, "rw")!!
        val m = MediaMuxer(pfd!!.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = m

        val c = createCodec(w, h, fps)
        codec = c
        val surface = c.createInputSurface()
        c.start()

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopRec(); stopSelf() }
        }, Handler(Looper.getMainLooper()))

        running = true
        display = p.createVirtualDisplay(
            "rec", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null
        )

        worker = Thread {
            val info = MediaCodec.BufferInfo()
            var track = -1
            try {
                while (true) {
                    val i = c.dequeueOutputBuffer(info, 10_000)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = m.addTrack(c.outputFormat)
                        m.start()
                        muxerStarted = true
                    } else if (i >= 0) {
                        val buf = c.getOutputBuffer(i)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxerStarted) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            m.writeSampleData(track, buf, info)
                        }
                        c.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } catch (_: Exception) {}
        }.also { it.start() }
    }

    @Synchronized
    private fun stopRec() {
        val wasRunning = running
        running = false
        try { display?.release() } catch (_: Exception) {}
        display = null
        if (wasRunning) {
            try { codec?.signalEndOfInputStream() } catch (_: Exception) {}
            try { worker?.join(3000) } catch (_: Exception) {}
        }
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        try { if (muxerStarted) muxer?.stop() } catch (_: Exception) {}
        try { muxer?.release() } catch (_: Exception) {}
        muxer = null
        muxerStarted = false
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        uri?.let {
            try {
                val cv = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                contentResolver.update(it, cv, null, null)
            } catch (_: Exception) {}
        }
        uri = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
    }

    override fun onDestroy() {
        stopRec()
        super.onDestroy()
    }
}
