package com.follow.clash.x6d.ui

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.follow.clash.x6d.FlClashApp
import com.follow.clash.x6d.R
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.databinding.ActivityMainBinding
import com.follow.clash.x6d.service.ClashVpnService
import com.follow.clash.x6d.util.MotionHelper
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                ClashVpnService.start(this)
            } else {
                Toast.makeText(this, "未授予 VPN 权限，无法启动代理", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = FlClashApp.instance.prefs
        binding.chipMotionToggle.isChecked = prefs.motionEnabled
        updateMotionChipText(prefs.motionEnabled)
        binding.chipMotionToggle.setOnCheckedChangeListener { chip, isChecked ->
            prefs.motionEnabled = isChecked
            updateMotionChipText(isChecked)
            MotionHelper.pulseClick(chip, isChecked)
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            val fragment: Fragment = when (item.itemId) {
                R.id.nav_dashboard -> DashboardFragment()
                R.id.nav_proxies -> ProxiesFragment()
                R.id.nav_profiles -> ProfilesFragment()
                R.id.nav_settings -> SettingsFragment()
                else -> DashboardFragment()
            }
            switchFragment(fragment)
            true
        }

        if (savedInstanceState == null) {
            binding.bottomNav.selectedItemId = R.id.nav_dashboard
        }

        // Pre-warm Go core in background so first VPN connect is instant
        lifecycleScope.launch {
            runCatching { ClashCoreManager.ensureInitialized() }
        }
    }

    private fun updateMotionChipText(enabled: Boolean) {
        binding.chipMotionToggle.text = if (enabled) "M3E 动效: 开" else "M3E 动效: 关"
    }

    fun syncMotionChip() {
        val enabled = FlClashApp.instance.prefs.motionEnabled
        if (binding.chipMotionToggle.isChecked != enabled) {
            binding.chipMotionToggle.isChecked = enabled
        }
        updateMotionChipText(enabled)
    }

    fun requestStartVpn() {
        val prepareIntent: Intent? = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            ClashVpnService.start(this)
        }
    }

    private fun switchFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
    }
}
