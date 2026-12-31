// SPDX-License-Identifier: MIT
package org.dmon.notes

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.dmon.notes.data.NoteStore
import org.dmon.notes.sync.DuplexSyncClient
import org.dmon.notes.ui.StickyNotesApp

class MainActivity : ComponentActivity() {
    private lateinit var store: NoteStore
    private lateinit var syncClient: DuplexSyncClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = NoteStore(this)
        syncClient = DuplexSyncClient(store)
        if (store.autoConnect && store.syncHost.isNotBlank() && store.syncPin.isNotBlank()) {
            syncClient.connect()
        } else {
            syncClient.startDiscovery()
        }
        setContent {
            StickyNotesApp(store = store, syncClient = syncClient)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Keep data safe; close socket cleanly when activity is torn down
        if (isFinishing) {
            syncClient.disconnect()
        }
    }
}
