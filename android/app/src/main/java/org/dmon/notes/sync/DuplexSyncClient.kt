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
            sendFrame(msg)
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
            sendFrame(msg)
        }
        store.onLocalHeadings = { headings ->
            val arr = JsonArray().apply { headings.forEach { add(it) } }
            val msg = JsonObject().apply {
                addProperty("type", "headings")
                addProperty("msgId", UUID.randomUUID().toString())
                add("headings", arr)
            }
            sendFrame(msg)
        }
    }

    fun startDiscovery() {
        if (discoveryJob?.isActive == true) return
        discoveryJob = scope.launch {
            val found = LinkedHashMap<String, DiscoveredHost>()
            var udp: DatagramSocket? = null
            try {
                udp = DatagramSocket(47822).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 2500
                }
            } catch (_: Throwable) {
                udp = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 2500
                }
            }
            // Send active discovery probe
            try {
                val probe = "DMON_NOTES_DISCOVER".toByteArray(Charsets.UTF_8)
                udp.send(DatagramPacket(probe, probe.size, InetAddress.getByName("255.255.255.255"), 47822))
            } catch (_: Throwable) {
            }
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + 9000
            while (isActive && System.currentTimeMillis() < deadline) {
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
                        found[devId] = DiscoveredHost(host, port, devId, devName)
                        _state.value = _state.value.copy(discovered = found.values.toList())
                    }
                } catch (_: Throwable) {
                }
            }
            try { udp.close() } catch (_: Throwable) {}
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
            var backoffMs = 1500L
            while (isActive && shouldRun) {
                try {
                    _state.value = _state.value.copy(connecting = true, error = "", statusText = "Connecting to $cleanHost:$resolvedPort…")
                    val s = Socket()
                    s.tcpNoDelay = true
                    s.keepAlive = true
                    s.connect(InetSocketAddress(cleanHost, resolvedPort), 5000)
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
                    backoffMs = 1500L

                    heartbeatJob?.cancel()
                    heartbeatJob = scope.launch {
                        while (isActive && s.isConnected && !s.isClosed) {
                            delay(15000)
                            sendFrame(JsonObject().apply { addProperty("type", "ping") })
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
                            statusText = "Reconnecting…",
                            error = e.message ?: "Connection interrupted"
                        )
                    }
                } finally {
                    heartbeatJob?.cancel()
                    closeSocket()
                }
                if (shouldRun) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15000L)
                }
            }
        }
    }

    fun disconnect() {
        shouldRun = false
        store.autoConnect = false
        connectionJob?.cancel()
        heartbeatJob?.cancel()
        closeSocket()
        _state.value = _state.value.copy(connected = false, connecting = false, peerName = "", statusText = "Offline")
    }

    fun requestResync() {
        if (!_state.value.connected) {
            if (store.syncHost.isNotEmpty() && store.syncPin.isNotEmpty()) connect()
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
                obj.getAsJsonObject("snapshot")?.let { snap ->
                    store.mergePayload(store.parseJson(snap))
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

    private fun closeSocket() {
        synchronized(writeLock) {
            try { writer?.close() } catch (_: Throwable) {}
            try { socket?.close() } catch (_: Throwable) {}
            writer = null
            socket = null
        }
    }
}
