package com.mirror.screen

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvLogs: TextView

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.values.all { it }
        if (allGranted) {
            log("Wszystkie uprawnienia przyznane!")
        } else {
            log("BŁĄD: Brak wymaganych uprawnień.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvLogs = findViewById(R.id.tvLogs)

        findViewById<Button>(R.id.btnSender).setOnClickListener {
            log("Wybrano tryb NADAJNIKA (Telefon)")
            // Tutaj dodamy start Wi-Fi Direct + MediaProjection
        }

        findViewById<Button>(R.id.btnReceiver).setOnClickListener {
            log("Wybrano tryb ODBIORNIKA (Tablet)")
            // Tutaj dodamy nasłuchiwanie Wi-Fi Direct + SurfaceView
        }

        checkAndRequestPermissions()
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
            log("Proszę o uprawnienia...")
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            log("Uprawnienia są już aktywne.")
        }
    }

    fun log(message: String) {
        runOnUiThread {
            tvLogs.append("> $message\n")
        }
    }
}
