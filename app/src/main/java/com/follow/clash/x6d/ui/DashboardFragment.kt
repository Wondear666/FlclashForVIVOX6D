package com.follow.clash.x6d.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.follow.clash.x6d.FlClashApp
import com.follow.clash.x6d.R
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.databinding.FragmentDashboardBinding
import com.follow.clash.x6d.model.ProxyMode
import com.follow.clash.x6d.service.ClashVpnService
import com.follow.clash.x6d.util.FormatUtils
import com.follow.clash.x6d.util.MotionHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DashboardFragment : Fragment() {
    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val prefs = FlClashApp.instance.prefs
        MotionHelper.fadeEnter(binding.root, prefs.motionEnabled)

        setupModeToggle()
        binding.btnToggleVpn.setOnClickListener { btn ->
            MotionHelper.pulseClick(btn, prefs.motionEnabled)
            val state = ClashVpnService.state.value
            if (state.running || state.starting) {
                ClashVpnService.stop(requireContext())
            } else {
                (activity as? MainActivity)?.requestStartVpn()
            }
        }

        binding.btnQuickLogs.setOnClickListener {
            MotionHelper.pulseClick(it, prefs.motionEnabled)
            startActivity(Intent(requireContext(), LogsActivity::class.java))
        }

        binding.btnQuickGc.setOnClickListener {
            MotionHelper.pulseClick(it, prefs.motionEnabled)
            ClashCoreManager.forceGC()
            Toast.makeText(requireContext(), "已触发 Go 内核内存回收", Toast.LENGTH_SHORT).show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ClashVpnService.state.collect { renderState() }
                }
                launch {
                    while (isActive) {
                        if (ClashVpnService.state.value.running) {
                            renderDuration()
                        }
                        delay(1000L)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        renderState()
    }

    private fun setupModeToggle() {
        val prefs = FlClashApp.instance.prefs
        val checkedId = when (prefs.proxyMode) {
            ProxyMode.RULE -> R.id.btnModeRule
            ProxyMode.GLOBAL -> R.id.btnModeGlobal
            ProxyMode.DIRECT -> R.id.btnModeDirect
        }
        binding.toggleProxyMode.check(checkedId)
        binding.toggleProxyMode.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = when (id) {
                R.id.btnModeGlobal -> ProxyMode.GLOBAL
                R.id.btnModeDirect -> ProxyMode.DIRECT
                else -> ProxyMode.RULE
            }
            if (prefs.proxyMode == mode) return@addOnButtonCheckedListener
            prefs.proxyMode = mode
            viewLifecycleOwner.lifecycleScope.launch {
                runCatching {
                    ClashCoreManager.updateMode(mode)
                }.onFailure {
                    if (isAdded) {
                        Toast.makeText(requireContext(), "切换模式失败: ${it.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun renderState() {
        val state = ClashVpnService.state.value
        val prefs = FlClashApp.instance.prefs
        val activeProfile = FlClashApp.instance.profileRepository.getProfile(prefs.activeProfileId)

        when {
            state.starting -> {
                binding.tvConnectionStatus.text = "正在启动..."
                binding.tvConnectionSubtitle.text = "正在加载 mihomo 内核与 TUN 路由"
                binding.btnToggleVpn.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.m3e_secondary))
            }
            state.running -> {
                binding.tvConnectionStatus.text = "已连接"
                renderDuration()
                binding.btnToggleVpn.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.status_connected))
            }
            else -> {
                binding.tvConnectionStatus.text = "已断开"
                binding.tvConnectionSubtitle.text = "点击右侧按钮启动 Clash TUN 代理"
                binding.btnToggleVpn.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.status_disconnected))
            }
        }

        val profileLabel = activeProfile?.name ?: state.activeProfileName.ifBlank { "未选择" }
        val nodeSuffix = state.currentProxyLabel.takeIf { it.isNotBlank() && state.running }?.let { " · $it" }.orEmpty()
        binding.tvActiveProfile.text = "当前配置: $profileLabel$nodeSuffix"

        if (!state.lastError.isNullOrBlank()) {
            binding.tvErrorBanner.visibility = View.VISIBLE
            binding.tvErrorBanner.text = "错误: ${state.lastError}"
        } else {
            binding.tvErrorBanner.visibility = View.GONE
        }

        binding.tvSpeedDown.text = "↓ ${FormatUtils.formatSpeed(state.speedDown)}"
        binding.tvSpeedUp.text = "↑ ${FormatUtils.formatSpeed(state.speedUp)}"
        binding.tvTotalDown.text = "↓ ${FormatUtils.formatBytes(state.totalDown)}"
        binding.tvTotalUp.text = "↑ ${FormatUtils.formatBytes(state.totalUp)}"
        binding.tvPortInfo.text =
            "本地 Mixed 端口: ${prefs.mixedPort} · TUN: ${prefs.tunStack} · ${if (prefs.allowLan) "LAN 开" else "LAN 关"}"
    }

    private fun renderDuration() {
        val state = ClashVpnService.state.value
        if (!state.running || state.startedAtMs <= 0L) return
        val dur = FormatUtils.formatDuration(System.currentTimeMillis() - state.startedAtMs)
        binding.tvConnectionSubtitle.text = "TUN 运行中 · 已连接 $dur"
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
