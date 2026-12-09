package com.follow.clash.x6d.data

import android.content.Context
import android.content.SharedPreferences
import com.follow.clash.x6d.model.AccessControlMode
import com.follow.clash.x6d.model.ProxyMode
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class AppPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("flclash_x6d_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    var activeProfileId: String?
        get() = prefs.getString(KEY_ACTIVE_PROFILE_ID, null)
        set(value) = prefs.edit().putString(KEY_ACTIVE_PROFILE_ID, value).apply()

    var proxyMode: ProxyMode
        get() = ProxyMode.fromCore(prefs.getString(KEY_PROXY_MODE, ProxyMode.RULE.coreValue))
        set(value) = prefs.edit().putString(KEY_PROXY_MODE, value.coreValue).apply()

    var motionEnabled: Boolean
        get() = prefs.getBoolean(KEY_MOTION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MOTION_ENABLED, value).apply()

    var mixedPort: Int
        get() = prefs.getInt(KEY_MIXED_PORT, 7890)
        set(value) = prefs.edit().putInt(KEY_MIXED_PORT, value.coerceIn(1024, 65535)).apply()

    var allowLan: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_LAN, false)
        set(value) = prefs.edit().putBoolean(KEY_ALLOW_LAN, value).apply()

    var ipv6Enabled: Boolean
        get() = prefs.getBoolean(KEY_IPV6, false)
        set(value) = prefs.edit().putBoolean(KEY_IPV6, value).apply()

    var dnsHijacking: Boolean
        get() = prefs.getBoolean(KEY_DNS_HIJACK, true)
        set(value) = prefs.edit().putBoolean(KEY_DNS_HIJACK, value).apply()

    var tunStack: String
        get() = prefs.getString(KEY_TUN_STACK, "gvisor") ?: "gvisor"
        set(value) = prefs.edit().putString(KEY_TUN_STACK, value).apply()

    var testUrl: String
        get() = prefs.getString(KEY_TEST_URL, DEFAULT_TEST_URL) ?: DEFAULT_TEST_URL
        set(value) = prefs.edit().putString(KEY_TEST_URL, value.ifBlank { DEFAULT_TEST_URL }).apply()

    var accessControlEnabled: Boolean
        get() = prefs.getBoolean(KEY_ACCESS_CONTROL_ENABLE, false)
        set(value) = prefs.edit().putBoolean(KEY_ACCESS_CONTROL_ENABLE, value).apply()

    var accessControlMode: AccessControlMode
        get() {
            val raw = prefs.getString(KEY_ACCESS_CONTROL_MODE, AccessControlMode.REJECT_SELECTED.name)
            return runCatching { AccessControlMode.valueOf(raw ?: "") }
                .getOrDefault(AccessControlMode.REJECT_SELECTED)
        }
        set(value) = prefs.edit().putString(KEY_ACCESS_CONTROL_MODE, value.name).apply()

    var accessControlPackages: Set<String>
        get() = prefs.getStringSet(KEY_ACCESS_CONTROL_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_ACCESS_CONTROL_PACKAGES, value.toSet()).apply()

    fun getSelectedMap(profileId: String): MutableMap<String, String> {
        val raw = prefs.getString("$KEY_SELECTED_PREFIX$profileId", null) ?: return mutableMapOf()
        return runCatching {
            val type = object : TypeToken<MutableMap<String, String>>() {}.type
            gson.fromJson<MutableMap<String, String>>(raw, type) ?: mutableMapOf()
        }.getOrDefault(mutableMapOf())
    }

    fun saveSelectedProxy(profileId: String, groupName: String, proxyName: String) {
        val map = getSelectedMap(profileId)
        map[groupName] = proxyName
        prefs.edit().putString("$KEY_SELECTED_PREFIX$profileId", gson.toJson(map)).apply()
    }

    companion object {
        const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
        private const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
        private const val KEY_PROXY_MODE = "proxy_mode"
        private const val KEY_MOTION_ENABLED = "motion_enabled"
        private const val KEY_MIXED_PORT = "mixed_port"
        private const val KEY_ALLOW_LAN = "allow_lan"
        private const val KEY_IPV6 = "ipv6_enabled"
        private const val KEY_DNS_HIJACK = "dns_hijacking"
        private const val KEY_TUN_STACK = "tun_stack"
        private const val KEY_TEST_URL = "test_url"
        private const val KEY_ACCESS_CONTROL_ENABLE = "access_control_enable"
        private const val KEY_ACCESS_CONTROL_MODE = "access_control_mode"
        private const val KEY_ACCESS_CONTROL_PACKAGES = "access_control_packages"
        private const val KEY_SELECTED_PREFIX = "selected_map_"
    }
}
