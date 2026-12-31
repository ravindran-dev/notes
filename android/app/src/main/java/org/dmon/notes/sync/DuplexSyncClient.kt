// SPDX-License-Identifier: MIT
package org.dmon.notes.sync

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.dmon.notes.data.DiscoveredHost
import org.dmon.notes.data.Note
import org.dmon.notes.data.NoteStore
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.UUID

data class SyncState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val peerName: String = "",
    val statusText: String = "Offline",
    val error: String = "",
    val lastSyncAt: Long = 0L,
    val discovered: List<DiscoveredHost> = emptyList(),
    val syncedThemeJson: String = ""
)

class DuplexSyncClient(private val store: NoteStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val _state = MutableStateFlow(SyncState(syncedThemeJson = store.syncedThemeJson))
    val state: StateFlow<SyncState> = _state.asStateFlow()

    @Volatile private var socket: Socket? = null
    @Volatile private var writer: BufferedWriter? = null
    @Volatile private var shouldRun = false
    private var connectionJob: Job? = null
    private var heartbeatJob: Job? = null
    private var discoveryJob: Job? = null
    private val writeLock = Any()

    init {
        store.onLocalUpsert = { note ->
            val msg = JsonObject().apply {
                addProperty("type", "patch")
                addProperty("msgId", UUID.randomUUID().toString())
                add("note", gson.toJsonTree(note))
            }
            if (!_state.value.connected) {
                store.hasPendingSync = true
                if (store.autoConnect && store.syncPin.isNotBlank()) wakeNow()
            } else {
                sendFrameOrQueue(msg)
            }
        }
        store.onLocalDelete = { id, deletedAt, deletedBy, deletedRev ->
            val msg = JsonObject().apply {
                addProperty("type", "delete")
                addProperty("msgId", UUID.randomUUID().toString())
                addProperty("id", id)
                addProperty("deletedAt", deletedAt)
                addProperty("deletedBy", deletedBy)
                addProperty("deletedRev", deletedRev)
            }
            if (!_state.value.connected) {
                store.hasPendingSync = true
                if (store.autoConnect && store.syncPin.isNotBlank()) wakeNow()
            } else {
                sendFrameOrQueue(msg)
            }
        }
        store.onLocalHeadings = { headings ->
            val arr = JsonArray().apply { headings.forEach { add(it) } }
            val msg = JsonObject().apply {
                addProperty("type", "headings")
                addProperty("msgId", UUID.randomUUID().toString())
                add("headings", arr)
            }
            if (!_state.value.connected) {
                store.hasPendingSync = true
                if (store.autoConnect && store.syncPin.isNotBlank()) wakeNow()
            } else {
                sendFrameOrQueue(msg)
            }
        }
    }

    /**
     * Immediately wakes discovery and reconnects on Wi-Fi regain or app resume
     * WITHOUT tearing down a connection that is already live or actively handshaking.
     */
    fun wakeNow() {
        if (!store.autoConnect) return
        if (_state.value.connected || _state.value.connecting || connectionJob?.isActive == true) {
            return
        }
        if (store.syncHost.isNotBlank() && store.syncPin.isNotBlank()) {
            connect(store.syncHost, store.syncPort, store.syncPin)
            startDiscovery(continuous = true)
        } else {
            startDiscovery(continuous = true)
        }
    }

    fun onNetworkLost() {
        heartbeatJob?.cancel()
        closeSocket()
        if (shouldRun) {
            _state.value = _state.value.copy(
                connected = false,
                connecting = false,
                statusText = "Waiting for Wi-Fi…"
            )
        }
    }

    fun startDiscovery(continuous: Boolean = false) {
        if (discoveryJob?.isActive == true) return
        discoveryJob = scope.launch {
            val found = LinkedHashMap<String, DiscoveredHost>()
            var udp: DatagramSocket? = null
            try {
                udp = DatagramSocket(47822).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1000
                }
            } catch (_: Throwable) {
                try {
                    udp = DatagramSocket().apply {
                        broadcast = true
                        soTimeout = 1000
                    }
                } catch (_: Throwable) {
                    return@launch
                }
            }
            val buf = ByteArray(2048)
            var lastProbeAt = 0L
            val deadline = if (continuous) Long.MAX_VALUE else System.currentTimeMillis() + 9000L
            try {
                while (isActive && System.currentTimeMillis() < deadline) {
                    if (continuous && _state.value.connected) break
                    val now = System.currentTimeMillis()
                    if (now - lastProbeAt > 1200L) {
                        lastProbeAt = now
                        val probe = "DMON_NOTES_DISCOVER".toByteArray(Charsets.UTF_8)
                        for (target in broadcastTargets()) {
                            try {
                                udp.send(DatagramPacket(probe, probe.size, target, 47822))
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        udp.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val obj = JsonParser.parseString(text).asJsonObject
                        if (obj.get("app")?.asString == "dmon-notes") {
                            val host = packet.address.hostAddress ?: continue
                            val port = obj.get("port")?.asInt ?: 47821
                            val devId = obj.get("deviceId")?.asString ?: host
                            val devName = obj.get("deviceName")?.asString ?: "Dmon Desktop"
                            val entry = DiscoveredHost(host, port, devId, devName)
                            found[devId] = entry
                            _state.value = _state.value.copy(discovered = found.values.toList())

                            // Auto-roam immediately if we already have a pairing PIN saved
                            if (store.autoConnect && store.syncPin.isNotBlank() && !_state.value.connected) {
                                val trusted = store.pairedDeviceId.isEmpty() || store.pairedDeviceId == devId
                                if (trusted) {
                                    val ipChanged = store.syncHost != host || store.syncPort != port
                                    store.syncHost = host
                                    store.syncPort = port
                                    if (ipChanged || connectionJob?.isActive != true) {
                                        connect(host, port, store.syncPin)
                                    }
                                    if (continuous) break
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            } finally {
                try { udp.close() } catch (_: Throwable) {}
            }
        }
    }

    fun connect(host: String = store.syncHost, port: Int = store.syncPort, pin: String = store.syncPin) {
        var cleanHost = host.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        var resolvedPort = port
        if (cleanHost.contains(':')) {
            val parts = cleanHost.split(':')
            if (parts.size == 2) {
                cleanHost = parts[0].trim()
                parts[1].trim().toIntOrNull()?.let { resolvedPort = it }
            }
        }
        val cleanPin = pin.trim()
        if (cleanHost.isEmpty() || cleanPin.isEmpty()) {
            _state.value = _state.value.copy(error = "Enter desktop IP and 6-digit PIN.", statusText = "Offline")
            return
        }
        store.syncHost = cleanHost
        store.syncPort = resolvedPort
        store.syncPin = cleanPin
        store.autoConnect = true
        shouldRun = true
        connectionJob?.cancel()
        connectionJob = scope.launch {
            var backoffMs = 400L
            while (isActive && shouldRun) {
                val targetHost = store.syncHost.ifBlank { cleanHost }
                val targetPort = store.syncPort
                try {
                    _state.value = _state.value.copy(
                        connecting = true,
                        error = "",
                        statusText = "Connecting to $targetHost:$targetPort…"
                    )
                    val s = Socket()
                    s.tcpNoDelay = true
                    s.keepAlive = true
                    // Generous 90s read timeout (with 15s keepalive ping) avoids flapping on power save.
                    s.soTimeout = 90000
                    s.connect(InetSocketAddress(targetHost, targetPort), 3500)
                    val w = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                    val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                    socket = s
                    writer = w

                    // Full-duplex handshake + initial snapshot push
                    val hello = JsonObject().apply {
                        addProperty("type", "hello")
                        addProperty("protocol", 2)
                        addProperty("pin", cleanPin)
                        addProperty("deviceId", store.deviceId)
                        addProperty("deviceName", store.deviceName)
                        add("snapshot", store.toJsonObject())
                    }
                    sendFrame(hello)
                    backoffMs = 800L

                    heartbeatJob?.cancel()
                    heartbeatJob = scope.launch {
                        while (isActive && s.isConnected && !s.isClosed) {
                            delay(15000)
                            sendFrameOrQueue(JsonObject().apply { addProperty("type", "ping") })
                        }
                    }

                    while (isActive && shouldRun) {
                        val line = r.readLine() ?: break
                        if (line.isBlank()) continue
                        handleFrame(line)
                    }
                } catch (e: Throwable) {
                    if (shouldRun) {
                        _state.value = _state.value.copy(
                            connected = false,
                            connecting = false,
                            statusText = "Searching on Wi-Fi…",
                            error = e.message ?: "Connection interrupted"
                        )
                        // Kick continuous UDP discovery so IP changes reconnect automatically
                        startDiscovery(continuous = true)
                    }
                } finally {
                    heartbeatJob?.cancel()
                    closeSocket()
                }
                if (shouldRun) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(6000L)
                }
            }
        }
    }

    fun disconnect() {
        shouldRun = false
        store.autoConnect = false
        discoveryJob?.cancel()
        connectionJob?.cancel()
        heartbeatJob?.cancel()
        closeSocket()
        _state.value = _state.value.copy(connected = false, connecting = false, peerName = "", statusText = "Offline")
    }

    fun requestResync() {
        if (!_state.value.connected) {
            wakeNow()
            return
        }
        val msg = JsonObject().apply {
            addProperty("type", "snapshot")
            addProperty("msgId", UUID.randomUUID().toString())
            add("data", store.toJsonObject())
        }
        sendFrame(msg)
    }

    private fun handleFrame(line: String) {
        val obj = try {
            JsonParser.parseString(line).asJsonObject
        } catch (_: Throwable) {
            return
        }
        when (obj.get("type")?.asString) {
            "welcome" -> {
                val peer = obj.get("deviceName")?.asString ?: "Dmon Desktop"
                val devId = obj.get("deviceId")?.asString ?: ""
                if (devId.isNotEmpty()) {
                    store.pairedDeviceId = devId
                }
                discoveryJob?.cancel()
                obj.getAsJsonObject("snapshot")?.let { snap ->
                    store.mergePayload(store.parseJson(snap))
                }
                // WhatsApp-style auto-flush: if anything changed offline, push full snapshot immediately.
                if (store.hasPendingSync) {
                    store.hasPendingSync = false
                    requestResync()
                }
                val themeRaw = obj.getAsJsonObject("theme")?.toString() ?: ""
                if (themeRaw.isNotEmpty()) {
                    store.syncedThemeJson = themeRaw
                }
                _state.value = _state.value.copy(
                    connected = true,
                    connecting = false,
                    peerName = peer,
                    statusText = "Live · $peer",
                    error = "",
                    lastSyncAt = System.currentTimeMillis(),
                    syncedThemeJson = if (themeRaw.isNotEmpty()) themeRaw else _state.value.syncedThemeJson
                )
            }
            "theme" -> {
                val themeRaw = obj.getAsJsonObject("theme")?.toString() ?: return
                store.syncedThemeJson = themeRaw
                _state.value = _state.value.copy(syncedThemeJson = themeRaw)
            }
            "error" -> {
                val err = obj.get("message")?.asString ?: "Sync error"
                if (obj.get("code")?.asString == "auth") {
                    shouldRun = false
                }
                _state.value = _state.value.copy(connected = false, connecting = false, error = err, statusText = "Auth error")
            }
            "ping" -> sendFrame(JsonObject().apply { addProperty("type", "pong") })
            "snapshot" -> {
                obj.getAsJsonObject("data")?.let { data ->
                    store.mergePayload(store.parseJson(data))
                    _state.value = _state.value.copy(lastSyncAt = System.currentTimeMillis())
                }
            }
            "patch" -> {
                obj.getAsJsonObject("note")?.let { nObj ->
                    val fake = JsonObject().apply { add("notes", JsonArray().apply { add(nObj) }) }
                    val note: Note? = store.parseJson(fake).notes.firstOrNull()
                    if (note != null) {
                        store.mergeRemoteNote(note)
                        _state.value = _state.value.copy(lastSyncAt = System.currentTimeMillis())
                    }
                }
            }
            "delete" -> {
                val id = obj.get("id")?.asString ?: return
                val at = obj.get("deletedAt")?.asLong ?: System.currentTimeMillis()
                val by = obj.get("deletedBy")?.asString ?: ""
                val rev = obj.get("deletedRev")?.asLong ?: 0L
                store.applyRemoteDelete(id, at, by, rev)
                _state.value = _state.value.copy(lastSyncAt = System.currentTimeMillis())
            }
            "headings" -> {
                val hs = mutableListOf<String>()
                obj.getAsJsonArray("headings")?.forEach { hs.add(it.asString) }
                store.applyRemoteHeadings(hs)
            }
        }
    }

    private fun sendFrameOrQueue(obj: JsonObject) {
        scope.launch {
            val ok = synchronized(writeLock) {
                try {
                    val w = writer ?: return@synchronized false
                    w.write(gson.toJson(obj))
                    w.write("\n")
                    w.flush()
                    true
                } catch (_: Throwable) {
                    false
                }
            }
            if (!ok) {
                if (obj.get("type")?.asString != "ping") {
                    store.hasPendingSync = true
                }
                closeSocket()
                _state.value = _state.value.copy(
                    connected = false,
                    connecting = false,
                    statusText = "Offline · queued"
                )
            }
        }
    }

    private fun sendFrame(obj: JsonObject) {
        scope.launch {
            synchronized(writeLock) {
                try {
                    val w = writer ?: return@synchronized
                    w.write(gson.toJson(obj))
                    w.write("\n")
                    w.flush()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Collects 255.255.255.255 plus every active interface's subnet broadcast
     * (covers phone-as-hotspot interfaces like ap0, swlan0, wlan1, rndis0).
     */
    private fun broadcastTargets(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        try {
            out.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Throwable) {
        }
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.interfaceAddresses) {
                    val bcast = addr.broadcast ?: continue
                    if (bcast.address.size == 4) {
                        out.add(bcast)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return out.toList()
    }

    private fun closeSocket() {
        synchronized(writeLock) {
            try { writer?.close() } catch (_: Throwable) {}
            try { socket?.close() } catch (_: Throwable) {}
            writer = null
            socket = null
        }
    }
}
