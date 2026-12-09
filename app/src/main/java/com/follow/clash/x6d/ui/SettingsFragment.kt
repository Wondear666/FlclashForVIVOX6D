package com.follow.clash.x6d.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.follow.clash.x6d.FlClashApp
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.databinding.FragmentSettingsBinding
import com.follow.clash.x6d.service.ClashVpnService
import com.follow.clash.x6d.util.MotionHelper
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class SettingsFragment : Fragment() {
    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val prefs = FlClashApp.instance.prefs
        MotionHelper.fadeEnter(binding.root, prefs.motionEnabled)

        binding.switchDnsHijack.isChecked = prefs.dnsHijacking
        binding.switchAllowLan.isChecked = prefs.allowLan
        binding.switchIpv6.isChecked = prefs.ipv6Enabled
        binding.switchMotion.isChecked = prefs.motionEnabled
        binding.btnTunStack.text = prefs.tunStack
        binding.btnMixedPort.text = prefs.mixedPort.toString()

        binding.switchDnsHijack.setOnCheckedChangeListener { _, checked ->
            prefs.dnsHijacking = checked
            Toast.makeText(requireContext(), "重连 VPN 后生效", Toast.LENGTH_SHORT).show()
        }

        binding.switchAllowLan.setOnCheckedChangeListener { _, checked ->
            prefs.allowLan = checked
            syncRuntimeConfig()
        }

        binding.switchIpv6.setOnCheckedChangeListener { _, checked ->
            prefs.ipv6Enabled = checked
            syncRuntimeConfig()
        }

        binding.switchMotion.setOnCheckedChangeListener { _, checked ->
            prefs.motionEnabled = checked
            (activity as? MainActivity)?.syncMotionChip()
        }

        binding.btnTunStack.setOnClickListener {
            val stacks = arrayOf("gvisor", "mixed", "system")
            val currentIdx = stacks.indexOf(prefs.tunStack).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("选择 TUN 协议栈")
                .setSingleChoiceItems(stacks, currentIdx) { dialog, which ->
                    prefs.tunStack = stacks[which]
                    binding.btnTunStack.text = stacks[which]
                    dialog.dismiss()
                    Toast.makeText(requireContext(), "重连 VPN 后生效", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        binding.btnMixedPort.setOnClickListener {
            val et = EditText(requireContext()).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(prefs.mixedPort.toString())
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("本地 Mixed 端口")
                .setView(et)
                .setPositiveButton("确定") { _, _ ->
                    val port = et.text.toString().toIntOrNull()
                    if (port != null && port in 1024..65535) {
                        prefs.mixedPort = port
                        binding.btnMixedPort.text = port.toString()
                        syncRuntimeConfig()
                    } else {
                        Toast.makeText(requireContext(), "端口范围 1024-65535", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        binding.btnOpenAccessControl.setOnClickListener {
            startActivity(Intent(requireContext(), AccessControlActivity::class.java))
        }

        binding.btnOpenLogs.setOnClickListener {
            startActivity(Intent(requireContext(), LogsActivity::class.java))
        }

        binding.btnEditTestUrl.setOnClickListener {
            val et = EditText(requireContext()).apply {
                setText(prefs.testUrl)
                setSingleLine(true)
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("延迟测速 URL")
                .setView(et)
                .setPositiveButton("保存") { _, _ ->
                    prefs.testUrl = et.text.toString().trim()
                    Toast.makeText(requireContext(), "已保存测速地址", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun syncRuntimeConfig() {
        if (!ClashVpnService.state.value.running) return
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { ClashCoreManager.applyRuntimeSettings(FlClashApp.instance.prefs) }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
