// SPDX-License-Identifier: MIT
package org.dmon.notes

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.dmon.notes.data.NoteStore
import org.dmon.notes.sync.DuplexSyncClient
import org.dmon.notes.ui.StickyNotesApp

class MainActivity : ComponentActivity() {
    private lateinit var store: NoteStore
    private lateinit var syncClient: DuplexSyncClient
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = NoteStore(this)
        syncClient = DuplexSyncClient(store)
        registerWifiCallback()
        syncClient.wakeNow()
        setContent {
            StickyNotesApp(store = store, syncClient = syncClient)
        }
    }

    override fun onResume() {
        super.onResume()
        syncClient.wakeNow()
    }

    private fun registerWifiCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                syncClient.wakeNow()
            }

            override fun onLost(network: Network) {
                // Keep hotspot/alternate links alive; wakeNow re-probes cleanly.
                syncClient.wakeNow()
            }
        }
        networkCallback = cb
        try {
            cm.registerNetworkCallback(request, cb)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        networkCallback?.let { cb ->
            try { connectivityManager?.unregisterNetworkCallback(cb) } catch (_: Throwable) {}
        }
        networkCallback = null
        // Keep data safe; close socket cleanly when activity is torn down
        if (isFinishing) {
            syncClient.disconnect()
        }
    }
}
