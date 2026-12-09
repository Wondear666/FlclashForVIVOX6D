package com.follow.clash.x6d.data

import android.content.Context
import com.follow.clash.x6d.model.Profile
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import java.io.File
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.TimeUnit

class ProfileRepository(private val context: Context) {
    private val gson = Gson()
    private val profilesDir = File(context.filesDir, "profiles").apply { mkdirs() }
    private val indexFile = File(profilesDir, "profiles_index.json")

    private val httpClient: OkHttpClient by lazy {
        val modernTls = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
            .build()
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectionSpecs(listOf(modernTls, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT))
            .build()
    }

    @Synchronized
    fun listProfiles(): List<Profile> {
        val loaded = if (indexFile.exists()) {
            runCatching {
                val type = object : TypeToken<List<Profile>>() {}.type
                gson.fromJson<List<Profile>>(indexFile.readText(), type) ?: emptyList()
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val existing = loaded.filter { File(it.filePath).exists() }
        if (existing.isEmpty()) {
            val builtIn = ensureBuiltInProfile()
            saveIndex(listOf(builtIn))
            return listOf(builtIn)
        }
        if (existing.size != loaded.size) {
            saveIndex(existing)
        }
        return existing
    }

    @Synchronized
    fun getProfile(id: String?): Profile? {
        val list = listProfiles()
        return list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    @Synchronized
    fun ensureBuiltInProfile(): Profile {
        val id = "builtin-direct"
        val file = File(profilesDir, "$id.yaml")
        if (!file.exists()) {
            file.writeText(DEFAULT_CONFIG_YAML)
        }
        return Profile(
            id = id,
            name = "内置默认配置 (直连测试)",
            url = "",
            filePath = file.absolutePath,
            updatedAt = System.currentTimeMillis(),
            isBuiltIn = true,
        )
    }

    suspend fun importFromUrl(url: String, customName: String? = null): Profile = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        require(trimmedUrl.startsWith("http://") || trimmedUrl.startsWith("https://")) {
            "请输入有效的 http:// 或 https:// 订阅链接"
        }
        val request = Request.Builder()
            .url(trimmedUrl)
            .header("User-Agent", "clash-verge/v2.0.0 FlClash/0.9.5 mihomo/1.19")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("下载订阅失败: HTTP ${response.code}")
            }
            val body = response.body?.string()?.trim().orEmpty()
            require(body.isNotEmpty()) { "订阅返回内容为空" }

            val id = UUID.randomUUID().toString()
            val file = File(profilesDir, "$id.yaml")
            file.writeText(normalizeYamlIfNeeded(body))

            val subInfo = parseSubscriptionUserinfo(response.header("subscription-userinfo"))
            val headerName = parseFilenameFromDisposition(response.header("content-disposition"))
            val name = customName?.trim()?.takeIf { it.isNotEmpty() }
                ?: headerName
                ?: trimmedUrl.substringAfter("://").substringBefore("/").ifBlank { "订阅配置" }

            val profile = Profile(
                id = id,
                name = name,
                url = trimmedUrl,
                filePath = file.absolutePath,
                updatedAt = System.currentTimeMillis(),
                uploadBytes = subInfo.upload,
                downloadBytes = subInfo.download,
                totalBytes = subInfo.total,
                expireSeconds = subInfo.expire,
                isBuiltIn = false,
            )
            addOrUpdate(profile)
            profile
        }
    }

    suspend fun updateProfile(profile: Profile): Profile = withContext(Dispatchers.IO) {
        require(profile.url.isNotBlank()) { "本地配置没有订阅链接，无法在线更新" }
        val request = Request.Builder()
            .url(profile.url.trim())
            .header("User-Agent", "clash-verge/v2.0.0 FlClash/0.9.5 mihomo/1.19")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("更新订阅失败: HTTP ${response.code}")
            }
            val body = response.body?.string()?.trim().orEmpty()
            require(body.isNotEmpty()) { "订阅返回内容为空" }
            File(profile.filePath).writeText(normalizeYamlIfNeeded(body))
            val subInfo = parseSubscriptionUserinfo(response.header("subscription-userinfo"))
            val updated = profile.copy(
                updatedAt = System.currentTimeMillis(),
                uploadBytes = if (subInfo.total > 0) subInfo.upload else profile.uploadBytes,
                downloadBytes = if (subInfo.total > 0) subInfo.download else profile.downloadBytes,
                totalBytes = if (subInfo.total > 0) subInfo.total else profile.totalBytes,
                expireSeconds = if (subInfo.expire > 0) subInfo.expire else profile.expireSeconds,
            )
            addOrUpdate(updated)
            updated
        }
    }

    @Synchronized
    fun importFromContent(name: String, yamlContent: String): Profile {
        require(yamlContent.isNotBlank()) { "配置内容不能为空" }
        val id = UUID.randomUUID().toString()
        val file = File(profilesDir, "$id.yaml")
        file.writeText(normalizeYamlIfNeeded(yamlContent))
        val profile = Profile(
            id = id,
            name = name.trim().ifBlank { "本地配置 ${id.take(6)}" },
            url = "",
            filePath = file.absolutePath,
            updatedAt = System.currentTimeMillis(),
            isBuiltIn = false,
        )
        addOrUpdate(profile)
        return profile
    }

    @Synchronized
    fun deleteProfile(id: String) {
        val current = listProfiles()
        val target = current.firstOrNull { it.id == id } ?: return
        runCatching { File(target.filePath).delete() }
        val remaining = current.filterNot { it.id == id }
        if (remaining.isEmpty()) {
            saveIndex(listOf(ensureBuiltInProfile()))
        } else {
            saveIndex(remaining)
        }
    }

    @Synchronized
    fun renameProfile(id: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val updated = listProfiles().map { if (it.id == id) it.copy(name = trimmed) else it }
        saveIndex(updated)
    }

    fun readProfileContent(profile: Profile): String =
        runCatching { File(profile.filePath).readText() }.getOrDefault("")

    fun saveProfileContent(profile: Profile, content: String) {
        File(profile.filePath).writeText(content)
        addOrUpdate(profile.copy(updatedAt = System.currentTimeMillis()))
    }

    @Synchronized
    private fun addOrUpdate(profile: Profile) {
        val list = listProfiles().toMutableList()
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) {
            list[idx] = profile
        } else {
            list.add(0, profile)
        }
        saveIndex(list)
    }

    @Synchronized
    private fun saveIndex(profiles: List<Profile>) {
        indexFile.writeText(gson.toJson(profiles))
    }

    private fun normalizeYamlIfNeeded(raw: String): String {
        val trimmed = raw.trim()
        // If someone pasted a valid Clash YAML, keep it as-is
        if (trimmed.contains("proxies:") || trimmed.contains("proxy-groups:") || trimmed.contains("rules:")) {
            return trimmed
        }
        return trimmed
    }

    private data class SubUserInfo(
        val upload: Long = 0L,
        val download: Long = 0L,
        val total: Long = 0L,
        val expire: Long = 0L,
    )

    private fun parseSubscriptionUserinfo(header: String?): SubUserInfo {
        if (header.isNullOrBlank()) return SubUserInfo()
        var upload = 0L
        var download = 0L
        var total = 0L
        var expire = 0L
        header.split(";").forEach { part ->
            val kv = part.trim().split("=", limit = 2)
            if (kv.size == 2) {
                val v = kv[1].trim().toLongOrNull() ?: 0L
                when (kv[0].trim().lowercase()) {
                    "upload" -> upload = v
                    "download" -> download = v
                    "total" -> total = v
                    "expire" -> expire = v
                }
            }
        }
        return SubUserInfo(upload, download, total, expire)
    }

    private fun parseFilenameFromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val utf8Match = Regex("""filename\*=UTF-8''([^;\s]+)""", RegexOption.IGNORE_CASE).find(header)
        if (utf8Match != null) {
            return runCatching {
                URLDecoder.decode(utf8Match.groupValues[1], "UTF-8").removeSuffix(".yaml").removeSuffix(".yml")
            }.getOrNull()
        }
        val plainMatch = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(header)
        return plainMatch?.groupValues?.get(1)?.trim()?.removeSuffix(".yaml")?.removeSuffix(".yml")
    }

    companion object {
        private val DEFAULT_CONFIG_YAML = """
            mixed-port: 7890
            allow-lan: false
            mode: rule
            log-level: info
            ipv6: false
            dns:
              enable: true
              enhanced-mode: fake-ip
              fake-ip-range: 198.18.0.1/16
              nameserver:
                - 223.5.5.5
                - 119.29.29.29
            proxies: []
            proxy-groups:
              - name: PROXY
                type: select
                proxies:
                  - DIRECT
            rules:
              - MATCH,PROXY
        """.trimIndent()
    }
}
