package com.mirror.screen

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.projection.MediaProjectionManager
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class MainActivity : AppCompatActivity() {

    private lateinit var tvLogs: TextView
    private lateinit var surfaceView: SurfaceView
    private lateinit var controlPanel: LinearLayout
    private lateinit var spinnerQuality: Spinner
    private lateinit var cbSendAudio: CheckBox
    private lateinit var cbExtendMode: CheckBox

    private var wifiDirectHelper: WifiDirectHelper? = null
    private var targetIpAddress: String = ""
    private var isServerRunning = false

    private var selectedQuality = 1
    private var manualWidth = 1080
    private var manualHeight = 2352
    private var lastVideoW = 0
    private var lastVideoH = 0

    private var touchOutputStream: DataOutputStream? = null
    private var touchSocket: Socket? = null
    private var secondPresentation: SecondScreenPresentation? = null

    private var deviceDialog: AlertDialog? = null
    private val discoveredDevices = mutableListOf<WifiP2pDevice>()
    private lateinit var deviceListAdapter: ArrayAdapter<String>

    private val logReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "com.mirror.screen.SHOW_PRESENTATION") {
                val disp = ScreenCaptureService.secondaryDisplay ?: return
                try {
                    secondPresentation?.dismiss()
                    secondPresentation = SecondScreenPresentation(this@MainActivity, disp) {
                        RemoteControlService.instance?.triggerBackOnSecondaryDisplay()
                    }
                    secondPresentation?.show()
                    log("Wyświetlono pulpit na 2. ekranie!")
                } catch (e: Exception) {
                    log("Błąd wyświetlania pulpitu: ${e.message}")
                }
                return
            }
            val msg = intent?.getStringExtra(ScreenCaptureService.EXTRA_LOG_MSG)
            if (msg != null) log(msg)
        }
    }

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
            log("Uruchamiam przesyłanie do $targetIpAddress...")
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_DATA, result.data)
                putExtra(ScreenCaptureService.EXTRA_TARGET_IP, targetIpAddress)
                putExtra(ScreenCaptureService.EXTRA_QUALITY, selectedQuality)
                putExtra(ScreenCaptureService.EXTRA_CUSTOM_W, manualWidth)
                putExtra(ScreenCaptureService.EXTRA_CUSTOM_H, manualHeight)
                putExtra(ScreenCaptureService.EXTRA_SEND_AUDIO, cbSendAudio.isChecked)
                putExtra(ScreenCaptureService.EXTRA_EXTEND_MODE, cbExtendMode.isChecked)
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
        spinnerQuality = findViewById(R.id.spinnerQuality)
        cbSendAudio = findViewById(R.id.cbSendAudio)
        cbExtendMode = findViewById(R.id.cbExtendMode)

        setupQualitySpinner(false)
        cbExtendMode.setOnCheckedChangeListener { _, isChecked ->
            setupQualitySpinner(isChecked)
        }

        setupTouchForwarding()
        deviceListAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())

        findViewById<Button>(R.id.btnEnableTouch).setOnClickListener {
            log("Otwieram Ułatwienia dostępu — włącz 'ScreenMirror' na liście.")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnSenderP2p).setOnClickListener { startSenderP2pMode() }
        findViewById<Button>(R.id.btnSenderWifi).setOnClickListener {
            showIpInputDialog("Połączenie Wi-Fi / Hotspot", "Wpisz IP tabletu", "192.168.43.1")
        }
        findViewById<Button>(R.id.btnSenderUsb).setOnClickListener { startSenderUsbMode() }

        findViewById<Button>(R.id.btnStopStream).setOnClickListener {
            secondPresentation?.dismiss()
            secondPresentation = null
            stopService(Intent(this, ScreenCaptureService::class.java))
            log("Zatrzymano transmisję.")
        }

        findViewById<Button>(R.id.btnResumeStream).setOnClickListener {
            if (targetIpAddress.isNotEmpty()) {
                log("Wznawiam transmisję do $targetIpAddress...")
                requestScreenCapture(targetIpAddress)
            } else {
                log("Najpierw wybierz sposób połączenia (1, 2 lub 3).")
            }
        }

        findViewById<Button>(R.id.btnReceiver).setOnClickListener { startReceiverMode() }

        checkAndRequestPermissions()

        if (ShizukuHelper.isAvailable() && !ShizukuHelper.hasPermission()) {
            ShizukuHelper.requestPermission()
        }

        val filter = IntentFilter(ScreenCaptureService.ACTION_LOG).apply {
            addAction("com.mirror.screen.SHOW_PRESENTATION")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(logReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(logReceiver, filter)
        }
    }
    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchForwarding() {
        surfaceView.setOnTouchListener { v, event ->
            val out = touchOutputStream ?: return@setOnTouchListener false
            if (v.width == 0 || v.height == 0) return@setOnTouchListener false

            val action = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> 0
                MotionEvent.ACTION_MOVE -> 1
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 2
                else -> return@setOnTouchListener true
            }

            val normX = (event.x / v.width.toFloat()).coerceIn(0f, 1f)
            val normY = (event.y / v.height.toFloat()).coerceIn(0f, 1f)

            Thread {
                try {
                    synchronized(out) {
                        out.writeInt(action)
                        out.writeFloat(normX)
                        out.writeFloat(normY)
                        out.flush()
                    }
                } catch (_: Exception) {}
            }.start()
            true
        }
    }

    private fun setupQualitySpinner(isExtend: Boolean = false) {
        val options = if (isExtend) {
            listOf(
                "1920x1200 (16:10 — Ultra niskie opóźnienie)",
                "2560x1600 (16:10 QHD+ — Zalecane)",
                "2880x1792 (16:10 Natywna Xiaomi Pad 6)",
                "Własna rozdzielczość (ręcznie)..."
            )
        } else {
            listOf(
                "720p (Ultra niskie opóźnienie)",
                "1080p (Zalecane — proporcje ekranu)",
                "1280p (Wysoka ostrość)",
                "Własna rozdzielczość (ręcznie)..."
            )
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)
        spinnerQuality.adapter = adapter
        spinnerQuality.setSelection(1)

        spinnerQuality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedQuality = pos
                if (pos == 3) showManualResolutionDialog()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun showManualResolutionDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val inputW = EditText(this).apply {
            hint = "Szerokość (np. 1080)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(manualWidth.toString())
        }
        val inputH = EditText(this).apply {
            hint = "Wysokość (np. 2352)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(manualHeight.toString())
        }
        layout.addView(inputW)
        layout.addView(inputH)

        AlertDialog.Builder(this)
            .setTitle("Ręczna rozdzielczość (px)")
            .setMessage("Wpisz wymiary (zostaną zaokrąglone do wielokrotności 16):")
            .setView(layout)
            .setPositiveButton("Zapisz") { _, _ ->
                manualWidth = inputW.text.toString().toIntOrNull() ?: 1080
                manualHeight = inputH.text.toString().toIntOrNull() ?: 2352
                log("Ustawiono własną rozdzielczość: ${manualWidth}x${manualHeight}")
            }
            .setNegativeButton("Anuluj") { _, _ -> spinnerQuality.setSelection(1) }
            .show()
    }

    private fun startSenderP2pMode() {
        log("Uruchamiam tryb Wi-Fi Direct...")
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
                    val names = peers.map {
                        "${it.deviceName.ifBlank { "Nieznane urządzenie" }}\n(${it.deviceAddress})"
                    }
                    deviceListAdapter.clear()
                    deviceListAdapter.addAll(names)
                    deviceListAdapter.notifyDataSetChanged()
                }
            },
            onConnected = { hostIp, _ ->
                runOnUiThread { deviceDialog?.dismiss() }
                requestScreenCapture(hostIp)
            }
        )
        wifiDirectHelper?.start()
    }

    private fun showIpInputDialog(title: String, hint: String, defaultIp: String) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_PHONE
            setText(defaultIp)
            this.hint = hint
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("Przepisz adres IP z ekranu tabletu:")
            .setView(input)
            .setPositiveButton("Połącz") { _, _ ->
                val ip = input.text.toString().trim()
                if (ip.isNotEmpty()) requestScreenCapture(ip)
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun startSenderUsbMode() {
        val usbIp = NetworkUtils.getUsbInterfaceIp()
        if (usbIp == null) {
            AlertDialog.Builder(this)
                .setTitle("Kabel USB nieaktywny")
                .setMessage("1. Połącz telefon z tabletem kablem USB.\n2. Włącz 'Tethering przez USB' w ustawieniach telefonu.\n3. Kliknij ODBIORNIK na tablecie i odczytaj IP USB.")
                .setPositiveButton("Ustawienia Tetheringu") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) } catch (_: Exception) {}
                }
                .setNegativeButton("Mam już włączone") { _, _ ->
                    showIpInputDialog("Adres IP tabletu po USB", "Wpisz IP USB", "192.168.42.")
                }
                .show()
        } else {
            showIpInputDialog("Połączenie po kablu USB", "Wpisz IP USB z tabletu", usbIp.substringBeforeLast(".") + ".")
        }
    }

    private fun requestScreenCapture(ip: String) {
        targetIpAddress = ip
        if (RemoteControlService.instance == null) {
            log("WSKAZÓWKA: Włącz dotyk w Ułatwieniach dostępu, aby sterować z tabletu.")
        }
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpManager.createScreenCaptureIntent())
    }

    private fun showDevicePickerDialog() {
        discoveredDevices.clear()
        deviceListAdapter.clear()
        deviceDialog?.dismiss()
        deviceDialog = AlertDialog.Builder(this)
            .setTitle("Wybierz tablet (Wi-Fi Direct)")
            .setAdapter(deviceListAdapter) { _, position ->
                discoveredDevices.getOrNull(position)?.let {
                    log("Wybrano: ${it.deviceName}")
                    wifiDirectHelper?.connectToDevice(it)
                }
            }
            .setNegativeButton("Anuluj") { dialog, _ ->
                wifiDirectHelper?.stop()
                dialog.dismiss()
            }
            .setCancelable(false)
            .show()
    }
    private fun startReceiverMode() {
        log("Uruchamiam tryb ODBIORNIKA (Tablet)...")
        log("--- TWOJE ADRESY IP ---")
        log(NetworkUtils.getLocalIpSummary())
        log("-----------------------")

        wifiDirectHelper?.stop()
        wifiDirectHelper = WifiDirectHelper(
            context = this,
            isReceiverMode = true,
            onLog = { log(it) },
            onConnected = { _, _ -> log("Połączono P2P! Czekam na strumień...") }
        )
        wifiDirectHelper?.start()

        if (!isServerRunning) {
            isServerRunning = true
            startAudioReceiverServer()
            Thread {
                var serverSocket: ServerSocket? = null
                try {
                    serverSocket = ServerSocket(ScreenCaptureService.PORT)
                    log("Serwer wideo i audio gotowy...")

                    while (isServerRunning) {
                        val client = serverSocket.accept()
                        client.tcpNoDelay = true
                        val senderIp = client.inetAddress.hostAddress ?: ""
                        log("Połączono z nadajnikiem: $senderIp")

                        connectTouchBackChannel(senderIp)

                        runOnUiThread {
                            controlPanel.visibility = View.GONE
                            surfaceView.visibility = View.VISIBLE
                        }

                        while (!surfaceView.holder.surface.isValid) {
                            Thread.sleep(20)
                        }
                        decodeStreamToSurface(DataInputStream(client.getInputStream()), surfaceView.holder)

                        try { touchSocket?.close() } catch (_: Exception) {}
                        touchOutputStream = null
                        lastVideoW = 0
                        lastVideoH = 0

                        runOnUiThread {
                            surfaceView.visibility = View.GONE
                            controlPanel.visibility = View.VISIBLE
                            log("Transmisja wstrzymana. Czekam na wznowienie...")
                        }
                    }
                } catch (e: Exception) {
                    log("Błąd serwera: ${e.message}")
                } finally {
                    isServerRunning = false
                    try { serverSocket?.close() } catch (_: Exception) {}
                }
            }.start()
        }
    }

    private fun connectTouchBackChannel(senderIp: String) {
        Thread {
            try {
                touchSocket?.close()
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(senderIp, RemoteControlService.TOUCH_PORT), 3000)
                touchSocket = sock
                touchOutputStream = DataOutputStream(sock.getOutputStream())
                log("Kanał dotyku połączony z telefonem!")
            } catch (_: Exception) {
                log("Kanał dotyku nieaktywny (włącz Ułatwienia dostępu na telefonie).")
            }
        }.start()
    }

    private fun startAudioReceiverServer() {
        Thread {
            var audioServer: ServerSocket? = null
            try {
                audioServer = ServerSocket(ScreenCaptureService.AUDIO_PORT)
                while (isServerRunning) {
                    val client = audioServer.accept()
                    client.tcpNoDelay = true
                    Thread { playAudioStream(client) }.start()
                }
            } catch (_: Exception) {
            } finally {
                try { audioServer?.close() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun playAudioStream(client: Socket) {
        val sampleRate = 48000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                }
            }
            .build()

        audioTrack.play()
        try {
            val input = client.getInputStream()
            val buffer = ByteArray(2048)
            while (isServerRunning) {
                val read = input.read(buffer)
                if (read <= 0) break
                audioTrack.write(buffer, 0, read)
            }
        } catch (_: Exception) {
        } finally {
            try {
                audioTrack.stop()
                audioTrack.release()
                client.close()
            } catch (_: Exception) {}
        }
    }
    private fun adjustSurfaceAspectRatio(videoW: Int, videoH: Int) {
        lastVideoW = videoW
        lastVideoH = videoH
        runOnUiThread {
            val rootView = surfaceView.parent as View
            val screenW = rootView.width
            val screenH = rootView.height
            if (screenW == 0 || screenH == 0 || videoW == 0 || videoH == 0) return@runOnUiThread

            val videoRatio = videoW.toFloat() / videoH.toFloat()
            val screenRatio = screenW.toFloat() / screenH.toFloat()

            val params = surfaceView.layoutParams as FrameLayout.LayoutParams
            params.gravity = Gravity.CENTER
            if (videoRatio > screenRatio) {
                params.width = screenW
                params.height = (screenW / videoRatio).toInt()
            } else {
                params.height = screenH
                params.width = (screenH * videoRatio).toInt()
            }
            surfaceView.layoutParams = params
        }
    }

    private fun decodeStreamToSurface(inputStream: DataInputStream, holder: SurfaceHolder) {
        var decoder: MediaCodec? = null
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            while (true) {
                val packetHeader = inputStream.readInt()

                if (packetHeader == -1) {
                    val videoW = inputStream.readInt()
                    val videoH = inputStream.readInt()
                    log("Otrzymano rozdzielczość strumienia: ${videoW}x${videoH}")
                    adjustSurfaceAspectRatio(videoW, videoH)

                    try {
                        decoder?.stop()
                        decoder?.release()
                    } catch (_: Exception) {}

                    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, videoW, videoH).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                        }
                    }
                    decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                        configure(format, holder.surface, null, 0)
                        start()
                    }
                    continue
                }

                if (packetHeader <= 0 || packetHeader > 8_000_000 || decoder == null) continue
                val frameData = ByteArray(packetHeader)
                inputStream.readFully(frameData)

                val inputIndex = decoder.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val inputBuffer = decoder.getInputBuffer(inputIndex)
                    inputBuffer?.clear()
                    inputBuffer?.put(frameData)
                    decoder.queueInputBuffer(inputIndex, 0, packetHeader, System.nanoTime() / 1000, 0)
                }

                var outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 0)
                while (outputIndex >= 0) {
                    decoder.releaseOutputBuffer(outputIndex, true)
                    outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 0)
                }
            }
        } catch (e: Exception) {
            log("Koniec strumienia: ${e.message}")
        } finally {
            try {
                decoder?.stop()
                decoder?.release()
            } catch (_: Exception) {}
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (lastVideoW > 0 && lastVideoH > 0) {
            surfaceView.post { adjustSurfaceAspectRatio(lastVideoW, lastVideoH) }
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
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    fun log(message: String) {
        runOnUiThread { tvLogs.append("> $message\n") }
    }

    override fun onDestroy() {
        isServerRunning = false
        secondPresentation?.dismiss()
        try { unregisterReceiver(logReceiver) } catch (_: Exception) {}
        try { touchSocket?.close() } catch (_: Exception) {}
        deviceDialog?.dismiss()
        wifiDirectHelper?.stop()
        super.onDestroy()
    }
}
