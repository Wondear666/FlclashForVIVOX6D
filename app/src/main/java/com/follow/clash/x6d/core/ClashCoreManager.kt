package com.follow.clash.x6d.core

import android.content.Context
import android.os.Build
import com.follow.clash.core.mobile.Mobile
import com.follow.clash.core.mobile.ResultHandler
import com.follow.clash.core.mobile.TunHandler
import com.follow.clash.x6d.data.AppPrefs
import com.follow.clash.x6d.model.CoreLogEntry
import com.follow.clash.x6d.model.Profile
import com.follow.clash.x6d.model.ProxyGroup
import com.follow.clash.x6d.model.ProxyMode
import com.follow.clash.x6d.model.ProxyNode
import com.follow.clash.x6d.model.TrafficSnapshot
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object ClashCoreManager {
    private const val MAX_LOGS = 300
    private val gson = Gson()
    private val initMutex = Mutex()
    private val initialized = AtomicBoolean(false)
    private val eventListenerAttached = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    private val _logs = MutableStateFlow<List<CoreLogEntry>>(emptyList())
    val logs: StateFlow<List<CoreLogEntry>> = _logs.asStateFlow()

    private val delayCache = ConcurrentHashMap<String, Int>()

    fun attachContext(context: Context) {
        appContext = context.applicationContext
    }

    fun getHomeDir(): File {
        val ctx = checkNotNull(appContext) { "ClashCoreManager context not attached" }
        return File(ctx.filesDir, "clash_home").apply { mkdirs() }
    }

    fun getCachedDelay(proxyName: String): Int? = delayCache[proxyName]

    fun clearDelayCache() {
        delayCache.clear()
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun appendLocalLog(level: String, message: String) {
        val entry = CoreLogEntry(
            timestamp = System.currentTimeMillis(),
            level = level.lowercase(),
            payload = message,
        )
        val current = _logs.value
        val next = if (current.size >= MAX_LOGS) {
            current.drop(current.size - MAX_LOGS + 1) + entry
        } else {
            current + entry
        }
        _logs.value = next
    }

    suspend fun ensureInitialized() {
        if (initialized.get()) return
        initMutex.withLock {
            if (initialized.get()) return
            withContext(Dispatchers.IO) {
                val ctx = checkNotNull(appContext) { "ClashCoreManager context not attached" }
                val homeDir = getHomeDir()
                extractGeoAssetsIfMissing(ctx, homeDir)

                // Touch native Go runtime
                Mobile.touch()
                attachEventListenerIfNeeded()

                val args = mapOf(
                    "home-dir" to homeDir.absolutePath,
                    "version" to Build.VERSION.SDK_INT,
                )
                invokeMethod("core.init", args)
                initialized.set(true)
                appendLocalLog("info", "Clash core initialized at ${homeDir.absolutePath} (API ${Build.VERSION.SDK_INT})")
            }
        }
    }

    private fun extractGeoAssetsIfMissing(context: Context, homeDir: File) {
        val files = listOf("geoip.metadb", "geosite.dat")
        for (name in files) {
            val target = File(homeDir, name)
            if (target.exists() && target.length() > 0L) continue
            runCatching {
                context.assets.open("geo/$name").use { input ->
                    target.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 16 * 1024)
                    }
                }
            }
        }
    }

    private fun attachEventListenerIfNeeded() {
        if (!eventListenerAttached.compareAndSet(false, true)) return
        Mobile.setEventListener(
            ResultHandler { raw ->
                if (raw == null || raw.isEmpty()) return@ResultHandler
                runCatching {
                    val text = raw.decodeToString()
                    val root = JsonParser.parseString(text)
                    handleEventJson(root)
                }
            },
        )
    }

    private fun handleEventJson(root: JsonElement) {
        if (!root.isJsonObject) return
        val obj = root.asJsonObject
        val result = obj.get("result") ?: return
        if (result.isJsonArray) {
            result.asJsonArray.forEach { item ->
                if (item.isJsonObject) handleSingleMessage(item.asJsonObject)
            }
        } else if (result.isJsonObject) {
            handleSingleMessage(result.asJsonObject)
        }
    }

    private fun handleSingleMessage(msg: JsonObject) {
        val type = msg.get("type")?.asString ?: return
        if (type == "log") {
            val data = msg.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
            val level = data.get("LogLevel")?.asString
                ?: data.get("type")?.asString
                ?: "info"
            val payload = data.get("Payload")?.asString
                ?: data.get("payload")?.asString
                ?: return
            appendLocalLog(level, payload)
        }
    }

    suspend fun setupProfile(profile: Profile, prefs: AppPrefs) {
        ensureInitialized()
        withContext(Dispatchers.IO) {
            val homeDir = getHomeDir()
            val configTarget = File(homeDir, "config.yaml")
            val sourceFile = File(profile.filePath)
            require(sourceFile.exists()) { "配置文件不存在: ${profile.name}" }
            sourceFile.copyTo(configTarget, overwrite = true)

            val selectedMap = prefs.getSelectedMap(profile.id)
            val setupParams = mapOf(
                "selected-map" to selectedMap,
                "options" to mapOf(
                    "test-url" to prefs.testUrl,
                    "skip-cert-verify" to false,
                    "delay-test-timeout" to 5000L,
                    "mitm-capture" to false,
                ),
            )
            invokeMethod("config.setup", setupParams)
            applyRuntimeSettings(prefs)
            appendLocalLog("info", "Applied profile: ${profile.name}")
        }
    }

    suspend fun applyRuntimeSettings(prefs: AppPrefs) {
        ensureInitialized()
        val updateParams = mapOf(
            "mode" to prefs.proxyMode.coreValue,
            "mixed-port" to prefs.mixedPort,
            "allow-lan" to prefs.allowLan,
            "ipv6" to prefs.ipv6Enabled,
            "log-level" to "info",
            "unified-delay" to true,
            "tcp-concurrent" to true,
            "find-process-mode" to "off",
        )
        invokeMethod("config.update", updateParams)
    }

    suspend fun updateMode(mode: ProxyMode) {
        ensureInitialized()
        invokeMethod("config.update", mapOf("mode" to mode.coreValue))
        appendLocalLog("info", "Switched proxy mode to ${mode.coreValue}")
    }

    suspend fun getProxies(): Pair<List<ProxyGroup>, Map<String, ProxyNode>> {
        ensureInitialized()
        return withContext(Dispatchers.IO) {
            val res = invokeMethod("proxy.list", null) ?: return@withContext emptyList<ProxyGroup>() to emptyMap()
            if (!res.isJsonObject) return@withContext emptyList<ProxyGroup>() to emptyMap()
            val obj = res.asJsonObject
            val groupOrder = mutableListOf<String>()
            obj.getAsJsonArray("all")?.forEach { el ->
                if (el.isJsonPrimitive) groupOrder.add(el.asString)
            }
            val proxiesObj = obj.getAsJsonObject("proxies") ?: JsonObject()
            val nodes = mutableMapOf<String, ProxyNode>()
            val groupsByName = mutableMapOf<String, ProxyGroup>()

            for ((key, value) in proxiesObj.entrySet()) {
                if (!value.isJsonObject) continue
                val pObj = value.asJsonObject
                val name = pObj.get("name")?.asString ?: key
                val type = pObj.get("type")?.asString ?: "Unknown"
                val providerName = pObj.get("provider-name")?.asString ?: ""
                val allEl = pObj.get("all")
                if (allEl != null && allEl.isJsonArray) {
                    val children = allEl.asJsonArray.mapNotNull { it.takeIf { c -> c.isJsonPrimitive }?.asString }
                    val now = pObj.get("now")?.takeIf { !it.isJsonNull }?.asString ?: ""
                    val hidden = pObj.get("hidden")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
                    groupsByName[name] = ProxyGroup(
                        name = name,
                        type = type,
                        now = now,
                        all = children,
                        hidden = hidden,
                    )
                }
                nodes[name] = ProxyNode(
                    name = name,
                    type = type,
                    providerName = providerName,
                    delayMs = delayCache[name],
                )
            }

            val orderedGroups = mutableListOf<ProxyGroup>()
            for (gName in groupOrder) {
                groupsByName[gName]?.let { if (!it.hidden) orderedGroups.add(it) }
            }
            for ((gName, g) in groupsByName) {
                if (!g.hidden && orderedGroups.none { it.name == gName }) {
                    orderedGroups.add(g)
                }
            }
            orderedGroups to nodes
        }
    }

    suspend fun selectProxy(groupName: String, proxyName: String): Boolean {
        ensureInitialized()
        val res = invokeMethod(
            "proxy.select",
            mapOf("group-name" to groupName, "proxy-name" to proxyName),
        )
        val changed = res?.takeIf { it.isJsonObject }?.asJsonObject?.get("changed")?.asBoolean ?: true
        if (changed) {
            appendLocalLog("info", "Selected [$proxyName] in group [$groupName]")
        }
        return changed
    }

    suspend fun testDelay(proxyName: String, testUrl: String, timeoutMs: Long = 5000L): Int {
        ensureInitialized()
        val res = invokeMethod(
            "proxy.testDelay",
            mapOf(
                "proxy-name" to proxyName,
                "test-url" to testUrl,
                "timeout" to timeoutMs,
            ),
            callTimeoutMs = timeoutMs + 3000L,
        )
        val value = res?.takeIf { it.isJsonObject }?.asJsonObject?.get("value")?.asInt ?: -2
        delayCache[proxyName] = value
        return value
    }

    suspend fun startLogs() {
        ensureInitialized()
        invokeMethod("log.start", null)
    }

    suspend fun stopLogs() {
        if (!initialized.get()) return
        runCatching { invokeMethod("log.stop", null) }
    }

    fun startListener() {
        runCatching { Mobile.startListener() }
    }

    fun stopListener() {
        runCatching { Mobile.stopListener() }
    }

    fun startTun(
        fd: Int,
        protectFn: (Int) -> Boolean,
        stack: String,
        address: String,
        dns: String,
        mtu: Int = 9000,
    ): Boolean {
        val optionsJson = gson.toJson(
            mapOf(
                "mtu" to mtu,
                "congestion-controller" to "",
            ),
        )
        return Mobile.startTun(
            fd,
            object : TunHandler {
                override fun protect(socketFd: Int): Boolean = protectFn(socketFd)
                override fun resolveUid(protocol: Int, source: String?, target: String?): Int = -1
                override fun resolvePackage(uid: Int): String = ""
            },
            stack,
            address,
            dns,
            optionsJson,
        )
    }

    fun stopTun() {
        runCatching { Mobile.stopTun() }
    }

    fun getTraffic(onlyProxy: Boolean = false): TrafficSnapshot {
        if (!initialized.get()) return TrafficSnapshot()
        return runCatching {
            val raw = Mobile.getTraffic(onlyProxy)
            gson.fromJson(raw, TrafficSnapshot::class.java) ?: TrafficSnapshot()
        }.getOrDefault(TrafficSnapshot())
    }

    fun getTotalTraffic(onlyProxy: Boolean = false): TrafficSnapshot {
        if (!initialized.get()) return TrafficSnapshot()
        return runCatching {
            val raw = Mobile.getTotalTraffic(onlyProxy)
            gson.fromJson(raw, TrafficSnapshot::class.java) ?: TrafficSnapshot()
        }.getOrDefault(TrafficSnapshot())
    }

    fun forceGC() {
        if (!initialized.get()) return
        runCatching { Mobile.forceGC() }
    }

    fun resetNetwork() {
        if (!initialized.get()) return
        runCatching { Mobile.resetNetwork() }
    }

    suspend fun invokeMethod(
        method: String,
        arguments: Any?,
        callTimeoutMs: Long = 15_000L,
    ): JsonElement? = withTimeout(callTimeoutMs) {
        suspendCancellableCoroutine { cont ->
            val payload = LinkedHashMap<String, Any?>().apply {
                put("id", UUID.randomUUID().toString())
                put("method", method)
                if (arguments != null) {
                    put("arguments", arguments)
                }
            }
            val json = gson.toJson(payload)
            Mobile.invokeMethod(
                json,
                ResultHandler { bytes ->
                    if (!cont.isActive) return@ResultHandler
                    try {
                        val raw = bytes?.decodeToString().orEmpty()
                        if (raw.isBlank()) {
                            cont.resume(null)
                            return@ResultHandler
                        }
                        var obj = JsonParser.parseString(raw).asJsonObject
                        val spillPath = obj.get("file")?.takeIf { !it.isJsonNull }?.asString
                        if (!spillPath.isNullOrBlank()) {
                            val spillFile = File(spillPath)
                            val spilledText = runCatching { spillFile.readText() }.getOrDefault("")
                            runCatching { spillFile.delete() }
                            if (spilledText.isNotBlank()) {
                                obj = JsonParser.parseString(spilledText).asJsonObject
                            }
                        }
                        val errEl = obj.get("error")
                        if (errEl != null && errEl.isJsonObject) {
                            val msg = errEl.asJsonObject.get("message")?.asString ?: "Core error"
                            cont.resumeWithException(IllegalStateException(msg))
                        } else {
                            val resultEl = obj.get("result")
                            cont.resume(if (resultEl == null || resultEl.isJsonNull) null else resultEl)
                        }
                    } catch (t: Throwable) {
                        cont.resumeWithException(t)
                    }
                },
            )
        }
    }
}
