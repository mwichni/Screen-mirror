package com.mirror.screen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: MediaCodec? = null
    private val isRunning = AtomicBoolean(false)

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val EXTRA_TARGET_IP = "target_ip"
        const val PORT = 5000
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY

        createNotificationChannel()
        val notification = Notification.Builder(this, "mirror_channel")
            .setContentTitle("ScreenMirror")
            .setContentText("Przesyłanie ekranu na tablet...")
            .setSmallIcon(R.drawable.ic_launcher)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DATA)
        }
        val targetIp = intent.getStringExtra(EXTRA_TARGET_IP) ?: "192.168.49.1"

        if (resultData != null && !isRunning.getAndSet(true)) {
            val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpManager.getMediaProjection(resultCode, resultData)
            Thread { streamScreen(targetIp) }.start()
        }

        return START_NOT_STICKY
    }

    private fun streamScreen(targetIp: String) {
        var socket: Socket? = null
        try {
            // Rozdzielczość zoptymalizowana pod płynność 60 FPS i niskie opóźnienie
            val width = 720
            val height = 1600
            val dpi = resources.displayMetrics.densityDpi

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000) // 6 Mbps
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }

            val inputSurface = encoder!!.createInputSurface()
            encoder!!.start()

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ScreenMirrorDisplay",
                width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                inputSurface, null, null
            )

            socket = Socket()
            socket.tcpNoDelay = true // Wyłącz algorytm Nagle'a dla zerowego buforowania sieciowego
            socket.connect(InetSocketAddress(targetIp, PORT), 5000)
            val outputStream = DataOutputStream(socket.getOutputStream())

            val bufferInfo = MediaCodec.BufferInfo()
            while (isRunning.get()) {
                val outputBufferId = encoder!!.dequeueOutputBuffer(bufferInfo, 10_000)
                if (outputBufferId >= 0) {
                    val encodedData = encoder!!.getOutputBuffer(outputBufferId)
                    if (encodedData != null && bufferInfo.size > 0) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)

                        val bytes = ByteArray(bufferInfo.size)
                        encodedData.get(bytes)

                        // Wyślij rozmiar ramki (4 bajty) + surowe dane H.264
                        outputStream.writeInt(bytes.size)
                        outputStream.write(bytes)
                        outputStream.flush()
                    }
                    encoder!!.releaseOutputBuffer(outputBufferId, false)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            isRunning.set(false)
            try { socket?.close() } catch (_: Exception) {}
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "mirror_channel",
                "Screen Mirroring",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        isRunning.set(false)
        try {
            virtualDisplay?.release()
            encoder?.stop()
            encoder?.release()
            mediaProjection?.stop()
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
