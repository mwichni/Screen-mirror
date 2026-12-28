package com.mirror.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket

class RemoteControlService : AccessibilityService() {

    private var isRunning = false
    private var serverSocket: ServerSocket? = null

    companion object {
        const val TOUCH_PORT = 5001
        var instance: RemoteControlService? = null
        @Volatile
        var activeDisplayId: Int = Display.DEFAULT_DISPLAY
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isRunning = true
        Thread { listenForTouches() }.start()
    }

    private fun listenForTouches() {
        try {
            serverSocket = ServerSocket(TOUCH_PORT)
            while (isRunning) {
                val client: Socket = serverSocket!!.accept()
                client.tcpNoDelay = true
                Thread { handleClient(client) }.start()
            }
        } catch (_: Exception) {}
    }

    private fun handleClient(socket: Socket) {
        try {
            val input = DataInputStream(socket.getInputStream())
            val path = Path()
            var startTime = 0L
            var lastX = 0f
            var lastY = 0f

            while (isRunning) {
                val action = input.readInt()
                val normX = input.readFloat()
                val normY = input.readFloat()

                val targetId = activeDisplayId
                val (realW, realH) = getTargetDisplaySize(targetId)
                val x = (normX * realW).coerceIn(1f, realW - 1f)
                val y = (normY * realH).coerceIn(1f, realH - 1f)

                when (action) {
                    0 -> {
                        path.reset()
                        path.moveTo(x, y)
                        lastX = x
                        lastY = y
                        startTime = System.currentTimeMillis()
                    }
                    1 -> {
                        path.lineTo(x, y)
                        lastX = x
                        lastY = y
                    }
                    2 -> {
                        if (lastX == x && lastY == y) {
                            path.lineTo(x + 1f, y + 1f)
                        }
                        val duration = (System.currentTimeMillis() - startTime).coerceIn(20L, 1500L)
                        val stroke = GestureDescription.StrokeDescription(path, 0L, duration)
                        val builder = GestureDescription.Builder().addStroke(stroke)

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && targetId != Display.DEFAULT_DISPLAY) {
                            builder.setDisplayId(targetId)
                        }
                        dispatchGesture(builder.build(), null, null)
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    fun triggerBackOnSecondaryDisplay() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun getTargetDisplaySize(displayId: Int): Pair<Int, Int> {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = dm.getDisplay(displayId)
        if (display != null) {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            return Pair(metrics.widthPixels, metrics.heightPixels)
        }
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return Pair(metrics.widthPixels, metrics.heightPixels)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        isRunning = false
        instance = null
        try { serverSocket?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}
