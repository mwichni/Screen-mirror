package com.mirror.screen

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper

class WifiDirectHelper(
    private val context: Context,
    private val isReceiverMode: Boolean,
    private val onLog: (String) -> Unit,
    private val onConnected: (hostAddress: String, isGroupOwner: Boolean) -> Unit
) {
    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var isConnecting = false

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    if (!isReceiverMode && !isConnecting) {
                        manager?.requestPeers(channel) { peers ->
                            val device = peers.deviceList.firstOrNull()
                            if (device != null) {
                                onLog("Znaleziono urządzenie: ${device.deviceName}")
                                connectToDevice(device)
                            }
                        }
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val networkInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO, NetworkInfo::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO)
                    }

                    if (networkInfo?.isConnected == true) {
                        manager?.requestConnectionInfo(channel) { info ->
                            val hostIp = info.groupOwnerAddress?.hostAddress
                            if (info.groupFormed && hostIp != null) {
                                onLog("Połączono P2P! IP Odbiornika: $hostIp (GO=${info.isGroupOwner})")
                                onConnected(hostIp, info.isGroupOwner)
                            }
                        }
                    } else {
                        isConnecting = false
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (manager == null) {
            onLog("BŁĄD: Urządzenie nie wspiera Wi-Fi Direct.")
            return
        }
        channel = manager.initialize(context, Looper.getMainLooper(), null)

        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }

        // Wyczyść stare grupy przed nowym połączeniem
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { initDiscovery() }
            override fun onFailure(reason: Int) { initDiscovery() }
        })
    }

    @SuppressLint("MissingPermission")
    private fun initDiscovery() {
        if (isReceiverMode) {
            // Tablet tworzy grupę jako Group Owner (otrzymuje stałe IP 192.168.49.1)
            manager?.createGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    onLog("Tablet gotowy (Group Owner). Czekam na telefon...")
                }
                override fun onFailure(reason: Int) {
                    onLog("Błąd tworzenia grupy P2P (kod: $reason). Upewnij się, że Wi-Fi i Lokalizacja są włączone.")
                }
            })
        } else {
            // Telefon szuka grupy tabletu
            manager?.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    onLog("Szukam tabletu w pobliżu...")
                }
                override fun onFailure(reason: Int) {
                    onLog("Błąd wyszukiwania P2P (kod: $reason). Włącz Wi-Fi i Lokalizację.")
                }
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: WifiP2pDevice) {
        isConnecting = true
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0 // Wymuś, aby to tablet pozostał Group Ownerem
        }
        manager?.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onLog("Wysyłanie żądania połączenia do ${device.deviceName}...")
            }
            override fun onFailure(reason: Int) {
                isConnecting = false
                onLog("Nie udało się połączyć (kod: $reason)")
            }
        })
    }

    fun stop() {
        try {
            context.unregisterReceiver(receiver)
            manager?.removeGroup(channel, null)
        } catch (_: Exception) {}
    }
}
