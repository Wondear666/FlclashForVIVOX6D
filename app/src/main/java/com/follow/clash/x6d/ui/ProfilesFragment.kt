package com.follow.clash.x6d.ui

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.follow.clash.x6d.FlClashApp
import com.follow.clash.x6d.R
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.databinding.FragmentProfilesBinding
import com.follow.clash.x6d.databinding.ItemProfileBinding
import com.follow.clash.x6d.model.Profile
import com.follow.clash.x6d.service.ClashVpnService
import com.follow.clash.x6d.util.FormatUtils
import com.follow.clash.x6d.util.MotionHelper
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProfilesFragment : Fragment() {
    private var _binding: FragmentProfilesBinding? = null
    private val binding get() = _binding!!

    private val openYamlLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importFromFileUri(uri)
            }
        }

    private val adapter = ProfileAdapter(
        onSelect = { profile -> activateProfile(profile) },
        onUpdate = { profile -> updateSubscription(profile) },
        onEdit = { profile -> showEditDialog(profile) },
        onDelete = { profile -> confirmDelete(profile) },
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentProfilesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        MotionHelper.fadeEnter(binding.root, FlClashApp.instance.prefs.motionEnabled)

        binding.rvProfiles.layoutManager = LinearLayoutManager(requireContext())
        binding.rvProfiles.adapter = adapter
        binding.rvProfiles.itemAnimator = null

        binding.fabImportProfile.setOnClickListener {
            MotionHelper.pulseClick(it, FlClashApp.instance.prefs.motionEnabled)
            showImportChooser()
        }

        refreshList()
    }

    private fun refreshList() {
        val repo = FlClashApp.instance.profileRepository
        val prefs = FlClashApp.instance.prefs
        val list = repo.listProfiles()
        if (prefs.activeProfileId == null || list.none { it.id == prefs.activeProfileId }) {
            prefs.activeProfileId = list.firstOrNull()?.id
        }
        adapter.submit(list, prefs.activeProfileId)
    }

    private fun showImportChooser() {
        val options = arrayOf("从订阅 URL 导入", "从剪贴板导入 (URL 或 YAML)", "从本地文件导入 (.yaml / .yml)")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("导入订阅配置")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showUrlImportDialog("")
                    1 -> importFromClipboard()
                    2 -> openYamlLauncher.launch(arrayOf("*/*"))
                }
            }
            .show()
    }

    private fun showUrlImportDialog(prefillUrl: String) {
        val ctx = requireContext()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etName = EditText(ctx).apply {
            hint = "配置名称（可选，留空自动识别）"
            setSingleLine(true)
        }
        val etUrl = EditText(ctx).apply {
            hint = "https://... Clash 订阅链接"
            setText(prefillUrl)
            setSingleLine(true)
        }
        container.addView(etName)
        container.addView(etUrl)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("从 URL 导入订阅")
            .setView(container)
            .setPositiveButton("下载导入") { _, _ ->
                val url = etUrl.text.toString().trim()
                val name = etName.text.toString().trim()
                downloadSubscription(url, name)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun downloadSubscription(url: String, name: String) {
        Toast.makeText(requireContext(), "正在下载订阅...", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                FlClashApp.instance.profileRepository.importFromUrl(url, name.ifBlank { null })
            }.onSuccess { profile ->
                FlClashApp.instance.prefs.activeProfileId = profile.id
                if (isAdded) {
                    refreshList()
                    Toast.makeText(requireContext(), "导入成功: ${profile.name}", Toast.LENGTH_SHORT).show()
                    applyIfRunning(profile)
                }
            }.onFailure { err ->
                if (isAdded) {
                    Toast.makeText(requireContext(), "导入失败: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun importFromClipboard() {
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(requireContext())?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            Toast.makeText(requireContext(), "剪贴板为空", Toast.LENGTH_SHORT).show()
            return
        }
        if (text.startsWith("http://") || text.startsWith("https://")) {
            showUrlImportDialog(text)
        } else {
            runCatching {
                val profile = FlClashApp.instance.profileRepository.importFromContent("剪贴板配置", text)
                FlClashApp.instance.prefs.activeProfileId = profile.id
                refreshList()
                Toast.makeText(requireContext(), "已从剪贴板导入 YAML 配置", Toast.LENGTH_SHORT).show()
                applyIfRunning(profile)
            }.onFailure { err ->
                Toast.makeText(requireContext(), "导入失败: ${err.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun importFromFileUri(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                val content = withContext(Dispatchers.IO) {
                    requireContext().contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("无法读取文件")
                }
                val fileName = uri.lastPathSegment?.substringAfterLast('/')
                    ?.removeSuffix(".yaml")
                    ?.removeSuffix(".yml")
                    ?.ifBlank { "本地 YAML" }
                    ?: "本地 YAML"
                FlClashApp.instance.profileRepository.importFromContent(fileName, content)
            }.onSuccess { profile ->
                FlClashApp.instance.prefs.activeProfileId = profile.id
                if (isAdded) {
                    refreshList()
                    Toast.makeText(requireContext(), "导入成功: ${profile.name}", Toast.LENGTH_SHORT).show()
                    applyIfRunning(profile)
                }
            }.onFailure { err ->
                if (isAdded) {
                    Toast.makeText(requireContext(), "文件导入失败: ${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun activateProfile(profile: Profile) {
        FlClashApp.instance.prefs.activeProfileId = profile.id
        ClashCoreManager.clearDelayCache()
        refreshList()
        applyIfRunning(profile)
        Toast.makeText(requireContext(), "已切换配置: ${profile.name}", Toast.LENGTH_SHORT).show()
    }

    private fun applyIfRunning(profile: Profile) {
        if (!ClashVpnService.state.value.running) return
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                ClashCoreManager.setupProfile(profile, FlClashApp.instance.prefs)
            }.onFailure { err ->
                if (isAdded) {
                    Toast.makeText(requireContext(), "热重载配置失败: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun updateSubscription(profile: Profile) {
        Toast.makeText(requireContext(), "正在更新 ${profile.name}...", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                FlClashApp.instance.profileRepository.updateProfile(profile)
            }.onSuccess { updated ->
                if (isAdded) {
                    refreshList()
                    Toast.makeText(requireContext(), "更新成功", Toast.LENGTH_SHORT).show()
                    if (FlClashApp.instance.prefs.activeProfileId == updated.id) {
                        applyIfRunning(updated)
                    }
                }
            }.onFailure { err ->
                if (isAdded) {
                    Toast.makeText(requireContext(), "更新失败: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showEditDialog(profile: Profile) {
        val ctx = requireContext()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 8)
        }
        val etName = EditText(ctx).apply {
            hint = "配置名称"
            setText(profile.name)
            setSingleLine(true)
        }
        val etContent = EditText(ctx).apply {
            hint = "YAML 配置内容"
            setText(FlClashApp.instance.profileRepository.readProfileContent(profile))
            minLines = 8
            maxLines = 14
            textSize = 11f
        }
        container.addView(etName)
        container.addView(etContent)

        MaterialAlertDialogBuilder(ctx)
            .setTitle("编辑配置")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val repo = FlClashApp.instance.profileRepository
                repo.renameProfile(profile.id, etName.text.toString())
                repo.saveProfileContent(profile.copy(name = etName.text.toString().trim().ifBlank { profile.name }), etContent.text.toString())
                refreshList()
                val updated = repo.getProfile(profile.id)
                if (updated != null && FlClashApp.instance.prefs.activeProfileId == updated.id) {
                    applyIfRunning(updated)
                }
                Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(profile: Profile) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除配置")
            .setMessage("确定删除「${profile.name}」吗？")
            .setPositiveButton("删除") { _, _ ->
                FlClashApp.instance.profileRepository.deleteProfile(profile.id)
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class ProfileAdapter(
        private val onSelect: (Profile) -> Unit,
        private val onUpdate: (Profile) -> Unit,
        private val onEdit: (Profile) -> Unit,
        private val onDelete: (Profile) -> Unit,
    ) : RecyclerView.Adapter<ProfileAdapter.Holder>() {
        private var items: List<Profile> = emptyList()
        private var activeId: String? = null

        fun submit(newItems: List<Profile>, activeProfileId: String?) {
            items = newItems
            activeId = activeProfileId
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = ItemProfileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position], items[position].id == activeId, onSelect, onUpdate, onEdit, onDelete)
        }

        class Holder(private val binding: ItemProfileBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind(
                profile: Profile,
                active: Boolean,
                onSelect: (Profile) -> Unit,
                onUpdate: (Profile) -> Unit,
                onEdit: (Profile) -> Unit,
                onDelete: (Profile) -> Unit,
            ) {
                val ctx = binding.root.context
                binding.tvProfileName.text = profile.name
                binding.tvProfileBadge.visibility = if (active) View.VISIBLE else View.GONE

                if (active) {
                    binding.cardProfile.strokeColor = ContextCompat.getColor(ctx, R.color.m3e_primary)
                    binding.cardProfile.strokeWidth = 3
                } else {
                    binding.cardProfile.strokeColor = ContextCompat.getColor(ctx, R.color.m3e_outline)
                    binding.cardProfile.strokeWidth = 1
                }

                val metaParts = mutableListOf<String>()
                if (profile.url.isNotBlank()) metaParts.add(profile.url) else metaParts.add("本地 YAML")
                metaParts.add("更新于 ${FormatUtils.formatTimestamp(profile.updatedAt)}")
                if (profile.totalBytes > 0L) {
                    val used = profile.uploadBytes + profile.downloadBytes
                    metaParts.add("已用 ${FormatUtils.formatBytes(used)} / ${FormatUtils.formatBytes(profile.totalBytes)} · 到期 ${FormatUtils.formatExpireDate(profile.expireSeconds)}")
                    binding.progressTraffic.visibility = View.VISIBLE
                    binding.progressTraffic.max = 100
                    binding.progressTraffic.progress = ((used.toDouble() / profile.totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                } else {
                    binding.progressTraffic.visibility = View.GONE
                }
                binding.tvProfileMeta.text = metaParts.joinToString("\n")

                binding.btnProfileUpdate.visibility = if (profile.url.isNotBlank()) View.VISIBLE else View.GONE
                binding.btnProfileUpdate.setOnClickListener { onUpdate(profile) }
                binding.btnProfileEdit.setOnClickListener { onEdit(profile) }
                binding.btnProfileDelete.setOnClickListener { onDelete(profile) }
                binding.root.setOnClickListener { onSelect(profile) }
            }
        }
    }
}
