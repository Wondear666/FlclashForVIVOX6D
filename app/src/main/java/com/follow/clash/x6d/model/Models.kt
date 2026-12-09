package com.follow.clash.x6d.model

import com.google.gson.annotations.SerializedName

data class Profile(
    val id: String,
    val name: String,
    val url: String = "",
    val filePath: String,
    val updatedAt: Long = System.currentTimeMillis(),
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireSeconds: Long = 0L,
    val isBuiltIn: Boolean = false,
)

enum class ProxyMode(val coreValue: String, val label: String) {
    RULE("rule", "规则"),
    GLOBAL("global", "全局"),
    DIRECT("direct", "直连");

    companion object {
        fun fromCore(value: String?): ProxyMode =
            entries.firstOrNull { it.coreValue.equals(value, ignoreCase = true) } ?: RULE
    }
}

enum class AccessControlMode {
    REJECT_SELECTED, // 黑名单：选中的应用绕过 VPN
    ACCEPT_SELECTED, // 白名单：仅选中的应用走 VPN
}

data class ProxyNode(
    val name: String,
    val type: String,
    val providerName: String = "",
    val delayMs: Int? = null, // null = untested, -1 = timeout, -2 = failed, >0 = ms
)

data class ProxyGroup(
    val name: String,
    val type: String,
    val now: String = "",
    val all: List<String> = emptyList(),
    val hidden: Boolean = false,
) {
    val isSelectable: Boolean
        get() = type.equals("Selector", ignoreCase = true) ||
            type.equals("Fallback", ignoreCase = true) ||
            type.equals("URLTest", ignoreCase = true)
}

data class TrafficSnapshot(
    @SerializedName("up") val up: Long = 0L,
    @SerializedName("down") val down: Long = 0L,
)

data class CoreLogEntry(
    val timestamp: Long = System.currentTimeMillis(),
    val level: String = "info",
    val payload: String = "",
)

data class AppInfoItem(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val isSelected: Boolean,
)

data class VpnRuntimeState(
    val running: Boolean = false,
    val starting: Boolean = false,
    val startedAtMs: Long = 0L,
    val speedUp: Long = 0L,
    val speedDown: Long = 0L,
    val totalUp: Long = 0L,
    val totalDown: Long = 0L,
    val activeProfileName: String = "",
    val currentProxyLabel: String = "",
    val lastError: String? = null,
)
