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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
        const val ACTION_LOG = "com.mirror.screen.LOG"
        const val EXTRA_LOG_MSG = "msg"
        const val PORT = 5000
    }

    private fun sendLog(msg: String) {
        val intent = Intent(ACTION_LOG).apply {
            setPackage(packageName)
            putExtra(EXTRA_LOG_MSG, msg)
        }
        sendBroadcast(intent)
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

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(1, notification)
            }
        } catch (e: Exception) {
            sendLog("BŁĄD startForeground: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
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
            try {
                val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = mpManager.getMediaProjection(resultCode, resultData)

                // Obowiązkowe w Androidzie 14+ (API 34+) przed utworzeniem VirtualDisplay
                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        sendLog("System zatrzymał przechwytywanie ekranu.")
                        isRunning.set(false)
                        stopSelf()
                    }
                }, Handler(Looper.getMainLooper()))

                sendLog("Usługa uruchomiona. Łączę z $targetIp:$PORT...")
                Thread { streamScreen(targetIp) }.start()
            } catch (e: Exception) {
                sendLog("BŁĄD MediaProjection: ${e.message}")
                isRunning.set(false)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    private fun streamScreen(targetIp: String) {
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(targetIp, PORT), 5000)
            sendLog("Połączono z serwerem wideo na tablecie!")

            val outputStream = DataOutputStream(socket.getOutputStream())

            val width = 720
            val height = 1280
            val dpi = resources.displayMetrics.densityDpi

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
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

            sendLog("Strumieniowanie obrazu aktywne ($width x $height)!")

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

                        outputStream.writeInt(bytes.size)
                        outputStream.write(bytes)
                        outputStream.flush()
                    }
                    encoder!!.releaseOutputBuffer(outputBufferId, false)
                }
            }
        } catch (e: Exception) {
            sendLog("BŁĄD transmisji: ${e.message}")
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
