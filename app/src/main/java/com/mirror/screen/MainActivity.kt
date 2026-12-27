package com.mirror.screen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.projection.MediaProjectionManager
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.DataInputStream
import java.net.ServerSocket

class MainActivity : AppCompatActivity() {

    private lateinit var tvLogs: TextView
    private lateinit var surfaceView: SurfaceView
    private lateinit var controlPanel: LinearLayout

    private var wifiDirectHelper: WifiDirectHelper? = null
    private var targetIpAddress: String = "192.168.49.1"
    private var isReceiving = false

    // Elementy okna wyboru urządzenia
    private var deviceDialog: AlertDialog? = null
    private val discoveredDevices = mutableListOf<WifiP2pDevice>()
    private lateinit var deviceListAdapter: ArrayAdapter<String>

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions.values.all { it }) {
            log("Wszystkie uprawnienia przyznane!")
        } else {
            log("BŁĄD: Brak wymaganych uprawnień.")
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            log("Zgoda przyznana! Uruchamiam strumień wideo...")
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_DATA, result.data)
                putExtra(ScreenCaptureService.EXTRA_TARGET_IP, targetIpAddress)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        } else {
            log("Anulowano udostępnianie ekranu.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        tvLogs = findViewById(R.id.tvLogs)
        surfaceView = findViewById(R.id.surfaceView)
        controlPanel = findViewById(R.id.controlPanel)

        deviceListAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())

        findViewById<Button>(R.id.btnSender).setOnClickListener {
            startSenderMode()
        }

        findViewById<Button>(R.id.btnReceiver).setOnClickListener {
            startReceiverMode()
        }

        checkAndRequestPermissions()
    }

    private fun startSenderMode() {
        log("Uruchamiam tryb NADAJNIKA (Telefon)...")
        showDevicePickerDialog()

        wifiDirectHelper?.stop()
        wifiDirectHelper = WifiDirectHelper(
            context = this,
            isReceiverMode = false,
            onLog = { log(it) },
            onPeersFound = { peers ->
                runOnUiThread {
                    discoveredDevices.clear()
                    discoveredDevices.addAll(peers)

                    val names = peers.map { device ->
                        val name = device.deviceName.ifBlank { "Nieznane urządzenie" }
                        "$name\n(${device.deviceAddress})"
                    }
                    deviceListAdapter.clear()
                    deviceListAdapter.addAll(names)
                    deviceListAdapter.notifyDataSetChanged()
                }
            },
            onConnected = { hostIp, _ ->
                runOnUiThread { deviceDialog?.dismiss() }
                targetIpAddress = hostIp
                log("Proszę o zgodę na nagrywanie ekranu...")
                val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpManager.createScreenCaptureIntent())
            }
        )
        wifiDirectHelper?.start()
    }

    private fun showDevicePickerDialog() {
        discoveredDevices.clear()
        deviceListAdapter.clear()

        deviceDialog?.dismiss()
        deviceDialog = AlertDialog.Builder(this)
            .setTitle("Wybierz tablet (Wi-Fi Direct)")
            .setAdapter(deviceListAdapter) { _, position ->
                val selectedDevice = discoveredDevices.getOrNull(position)
                if (selectedDevice != null) {
                    log("Wybrano: ${selectedDevice.deviceName}")
                    wifiDirectHelper?.connectToDevice(selectedDevice)
                }
            }
            .setNegativeButton("Anuluj") { dialog, _ ->
                wifiDirectHelper?.stop()
                log("Anulowano wyszukiwanie.")
                dialog.dismiss()
            }
            .setCancelable(false)
            .show()
    }

    private fun startReceiverMode() {
        log("Uruchamiam tryb ODBIORNIKA (Tablet)...")
        wifiDirectHelper?.stop()
        wifiDirectHelper = WifiDirectHelper(
            context = this,
            isReceiverMode = true,
            onLog = { log(it) },
            onConnected = { _, _ ->
                log("Telefon połączony! Czekam na obraz...")
            }
        )
        wifiDirectHelper?.start()

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) { isReceiving = false }
        })

        if (!isReceiving) {
            isReceiving = true
            Thread {
                try {
                    val serverSocket = ServerSocket(ScreenCaptureService.PORT)
                    log("Serwer wideo nasłuchuje na porcie ${ScreenCaptureService.PORT}...")
                    val client = serverSocket.accept()
                    client.tcpNoDelay = true
                    log("Odebrano połączenie wideo z telefonu!")

                    runOnUiThread {
                        controlPanel.visibility = View.GONE
                        surfaceView.visibility = View.VISIBLE
                    }

                    while (!surfaceView.holder.surface.isValid) {
                        Thread.sleep(20)
                    }
                    decodeStreamToSurface(DataInputStream(client.getInputStream()), surfaceView.holder)
                    serverSocket.close()
                } catch (e: Exception) {
                    log("Błąd odbiornika: ${e.message}")
                } finally {
                    isReceiving = false
                }
            }.start()
        }
    }

    private fun decodeStreamToSurface(inputStream: DataInputStream, holder: SurfaceHolder) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 720, 1600).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
        }
        val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        decoder.configure(format, holder.surface, null, 0)
        decoder.start()

        val bufferInfo = MediaCodec.BufferInfo()
        try {
            while (true) {
                val frameSize = inputStream.readInt()
                if (frameSize <= 0 || frameSize > 5_000_000) continue

                val frameData = ByteArray(frameSize)
                inputStream.readFully(frameData)

                val inputIndex = decoder.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val inputBuffer = decoder.getInputBuffer(inputIndex)
                    inputBuffer?.clear()
                    inputBuffer?.put(frameData)
                    decoder.queueInputBuffer(inputIndex, 0, frameSize, System.nanoTime() / 1000, 0)
                }

                var outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 0)
                while (outputIndex >= 0) {
                    decoder.releaseOutputBuffer(outputIndex, true)
                    outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 0)
                }
            }
        } catch (e: Exception) {
            log("Strumień zakończony: ${e.message}")
        } finally {
            try {
                decoder.stop()
                decoder.release()
            } catch (_: Exception) {}
        }
    }

    private fun checkAndRequestPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    fun log(message: String) {
        runOnUiThread {
            tvLogs.append("> $message\n")
        }
    }
    override fun onDestroy() {
        deviceDialog?.dismiss()
        wifiDirectHelper?.stop()
        super.onDestroy()
    }
}