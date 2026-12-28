package com.mirror.screen

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var presentation: SecondScreenPresentation? = null

    private val isRunning = AtomicBoolean(false)
    private val restartEncoderFlag = AtomicBoolean(false)

    private var qualityPreset = 1
    private var customWidth = 0
    private var customHeight = 0
    private var sendAudio = true
    private var extendMode = false

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val EXTRA_TARGET_IP = "target_ip"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_CUSTOM_W = "custom_w"
        const val EXTRA_CUSTOM_H = "custom_h"
        const val EXTRA_SEND_AUDIO = "send_audio"
        const val EXTRA_EXTEND_MODE = "extend_mode"
        const val ACTION_STOP = "com.mirror.screen.STOP_STREAM"
        const val ACTION_LOG = "com.mirror.screen.LOG"
        const val EXTRA_LOG_MSG = "msg"
        const val PORT = 5000
        const val AUDIO_PORT = 5002
    }

    private fun sendLog(msg: String) {
        val intent = Intent(ACTION_LOG).apply {
            setPackage(packageName)
            putExtra(EXTRA_LOG_MSG, msg)
        }
        sendBroadcast(intent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isRunning.get() && !extendMode) {
            sendLog("Wykryto obrót ekranu — dopasowuję proporcje...")
            restartEncoderFlag.set(true)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY

        if (intent.action == ACTION_STOP) {
            sendLog("Zatrzymano transmisję.")
            isRunning.set(false)
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE)

        val notification = Notification.Builder(this, "mirror_channel")
            .setContentTitle("ScreenMirror")
            .setContentText("Transmisja aktywna")
            .setSmallIcon(R.drawable.ic_launcher)
            .addAction(Notification.Action.Builder(null, "Zatrzymaj", stopPendingIntent).build())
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
        qualityPreset = intent.getIntExtra(EXTRA_QUALITY, 1)
        customWidth = intent.getIntExtra(EXTRA_CUSTOM_W, 0)
        customHeight = intent.getIntExtra(EXTRA_CUSTOM_H, 0)
        sendAudio = intent.getBooleanExtra(EXTRA_SEND_AUDIO, true)
        extendMode = intent.getBooleanExtra(EXTRA_EXTEND_MODE, false)

        if (resultData != null && !isRunning.getAndSet(true)) {
            try {
                val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = mpManager.getMediaProjection(resultCode, resultData)

                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        sendLog("System zakończył przechwytywanie.")
                        isRunning.set(false)
                        stopSelf()
                    }
                }, Handler(Looper.getMainLooper()))

                sendLog("Łączę z tabletem ($targetIp)...")
                Thread { streamScreen(targetIp) }.start()
                if (sendAudio) {
                    Thread { streamAudio(targetIp) }.start()
                }
            } catch (e: Exception) {
                sendLog("BŁĄD MediaProjection: ${e.message}")
                isRunning.set(false)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }
    @SuppressLint("MissingPermission")
    private fun streamAudio(targetIp: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || mediaProjection == null) return
        var audioSocket: Socket? = null
        try {
            val sampleRate = 48000
            val channelConfig = AudioFormat.CHANNEL_IN_STEREO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val minBufSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)

            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            audioRecord = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(audioFormat)
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelConfig)
                        .build()
                )
                .setBufferSizeInBytes(minBufSize * 2)
                .build()

            audioSocket = Socket()
            audioSocket.tcpNoDelay = true
            audioSocket.connect(InetSocketAddress(targetIp, AUDIO_PORT), 5000)
            val out = audioSocket.getOutputStream()

            audioRecord?.startRecording()
            sendLog("Strumień audio aktywny (48kHz Stereo).")

            val buffer = ByteArray(2048)
            while (isRunning.get()) {
                val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
                if (read > 0) out.write(buffer, 0, read)
            }
        } catch (e: Exception) {
            sendLog("Audio zatrzymane: ${e.message}")
        } finally {
            try {
                audioRecord?.stop()
                audioRecord?.release()
                audioSocket?.close()
            } catch (_: Exception) {}
        }
    }

    private fun calculateTargetSize(): Pair<Int, Int> {
        if (extendMode) {
            return when (qualityPreset) {
                0 -> Pair(1920, 1200)
                1 -> Pair(2560, 1600)
                2 -> Pair(2880, 1792)
                else -> {
                    val w = if (customWidth > 0) (customWidth / 16) * 16 else 2560
                    val h = if (customHeight > 0) (customHeight / 16) * 16 else 1600
                    Pair(w, h)
                }
            }
        }

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)

        val realW = metrics.widthPixels
        val realH = metrics.heightPixels
        val isLandscape = realW > realH

        if (qualityPreset == 3 && customWidth > 0 && customHeight > 0) {
            val w = if (isLandscape) maxOf(customWidth, customHeight) else minOf(customWidth, customHeight)
            val h = if (isLandscape) minOf(customWidth, customHeight) else maxOf(customWidth, customHeight)
            return Pair((w / 16) * 16, (h / 16) * 16)
        }

        val targetShortSide = when (qualityPreset) {
            0 -> 720
            1 -> 1080
            else -> 1280
        }

        val aspect = maxOf(realW, realH).toDouble() / minOf(realW, realH).toDouble()
        val longSide = (((targetShortSide * aspect).toInt() + 8) / 16) * 16

        return if (!isLandscape) {
            Pair(targetShortSide, longSide)
        } else {
            Pair(longSide, targetShortSide)
        }
    }

    private fun getTargetBitrate(): Int {
        return when {
            extendMode && qualityPreset == 2 -> 20_000_000
            extendMode -> 14_000_000
            qualityPreset == 0 -> 4_000_000
            qualityPreset == 1 -> 8_000_000
            else -> 12_000_000
        }
    }
    
    private fun streamScreen(targetIp: String) {
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(targetIp, PORT), 5000)
            val outputStream = DataOutputStream(socket.getOutputStream())
            val dpi = if (extendMode) 320 else resources.displayMetrics.densityDpi

            while (isRunning.get()) {
                restartEncoderFlag.set(false)
                val (width, height) = calculateTargetSize()

                outputStream.writeInt(-1)
                outputStream.writeInt(width)
                outputStream.writeInt(height)
                outputStream.flush()

                val targetFps = if (extendMode && qualityPreset == 2) 30 else 60

                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, getTargetBitrate())
                    setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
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

                val flags =                 if (extendMode) {
                    // Tworzymy niezależny ekran prezentacji przez DisplayManager (BEZ flagi PUBLIC!)
                    val displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                    val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

                    virtualDisplay = displayManager.createVirtualDisplay(
                        "SecondMonitorDisplay",
                        width, height, dpi, inputSurface, flags
                    )
                } else {
                    // Klasyczne klonowanie ekranu telefonu przez MediaProjection
                    virtualDisplay = mediaProjection?.createVirtualDisplay(
                        "ScreenMirrorDisplay",
                        width, height, dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        inputSurface, null, null
                    )
                }

                virtualDisplay = mediaProjection?.createVirtualDisplay(
                    if (extendMode) "SecondMonitorDisplay" else "ScreenMirrorDisplay",
                    width, height, dpi, flags, inputSurface, null, null
                )

                val createdDisplay = virtualDisplay?.display
                if (extendMode && createdDisplay != null) {
                    RemoteControlService.activeDisplayId = createdDisplay.displayId
                    Handler(Looper.getMainLooper()).post {
                        try {
                            presentation?.dismiss()
                            presentation = SecondScreenPresentation(this, createdDisplay) {
                                RemoteControlService.instance?.triggerBackOnSecondaryDisplay()
                            }
                            presentation?.show()
                            sendLog("Tryb 2. ekranu aktywny (${width}x${height} @ ${targetFps}fps, ID=${createdDisplay.displayId})")
                        } catch (e: Exception) {
                            sendLog("Błąd pulpitu 2. ekranu: ${e.message}")
                        }
                    }
                } else {
                    RemoteControlService.activeDisplayId = Display.DEFAULT_DISPLAY
                    sendLog("Klonowanie ekranu aktywne: ${width}x${height} @ ${targetFps}fps")
                }

                val bufferInfo = MediaCodec.BufferInfo()
                while (isRunning.get() && !restartEncoderFlag.get()) {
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

                try {
                    virtualDisplay?.release()
                    encoder?.stop()
                    encoder?.release()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            sendLog("Rozłączono: ${e.message}")
        } finally {
            isRunning.set(false)
            RemoteControlService.activeDisplayId = Display.DEFAULT_DISPLAY
            Handler(Looper.getMainLooper()).post {
                try { presentation?.dismiss() } catch (_: Exception) {}
            }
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
        RemoteControlService.activeDisplayId = Display.DEFAULT_DISPLAY
        Handler(Looper.getMainLooper()).post {
            try { presentation?.dismiss() } catch (_: Exception) {}
        }
        try {
            virtualDisplay?.release()
            encoder?.stop()
            encoder?.release()
            audioRecord?.stop()
            audioRecord?.release()
            mediaProjection?.stop()
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
