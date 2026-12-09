package com.follow.clash.x6d.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.follow.clash.x6d.FlClashApp
import com.follow.clash.x6d.R
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.databinding.FragmentProxiesBinding
import com.follow.clash.x6d.databinding.ItemProxyNodeBinding
import com.follow.clash.x6d.model.ProxyGroup
import com.follow.clash.x6d.model.ProxyNode
import com.follow.clash.x6d.service.ClashVpnService
import com.follow.clash.x6d.util.MotionHelper
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class ProxiesFragment : Fragment() {
    private var _binding: FragmentProxiesBinding? = null
    private val binding get() = _binding!!

    private var groups: List<ProxyGroup> = emptyList()
    private var nodeMap: Map<String, ProxyNode> = emptyMap()
    private var selectedGroupName: String? = null
    private var delayJob: Job? = null

    private val adapter = ProxyNodeAdapter(
        onClick = { node -> onSelectNode(node) },
        onLongClick = { node -> testSingleNode(node) },
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentProxiesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        MotionHelper.fadeEnter(binding.root, FlClashApp.instance.prefs.motionEnabled)

        binding.rvProxies.layoutManager = GridLayoutManager(requireContext(), 2)
        binding.rvProxies.adapter = adapter
        binding.rvProxies.itemAnimator = null // Avoid RecyclerView animation jank on Mali-T760

        binding.swipeRefreshProxies.setOnRefreshListener { loadProxies() }
        binding.btnTestGroupDelay.setOnClickListener {
            MotionHelper.pulseClick(it, FlClashApp.instance.prefs.motionEnabled)
            testCurrentGroupDelays()
        }

        loadProxies()
    }

    private fun loadProxies() {
        binding.swipeRefreshProxies.isRefreshing = true
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                val prefs = FlClashApp.instance.prefs
                if (!ClashVpnService.state.value.running) {
                    val profile = FlClashApp.instance.profileRepository.getProfile(prefs.activeProfileId)
                    if (profile != null) {
                        ClashCoreManager.setupProfile(profile, prefs)
                    }
                }
                ClashCoreManager.getProxies()
            }
            if (!isAdded) return@launch
            binding.swipeRefreshProxies.isRefreshing = false
            result.onSuccess { (loadedGroups, loadedNodes) ->
                groups = loadedGroups
                nodeMap = loadedNodes
                renderGroups()
            }.onFailure { err ->
                binding.tvEmptyProxies.visibility = View.VISIBLE
                binding.tvEmptyProxies.text = "加载代理失败: ${err.message}"
            }
        }
    }

    private fun renderGroups() {
        binding.chipGroupProxyGroups.removeAllViews()
        if (groups.isEmpty()) {
            binding.tvEmptyProxies.visibility = View.VISIBLE
            adapter.submit(emptyList(), "")
            return
        }
        binding.tvEmptyProxies.visibility = View.GONE
        if (selectedGroupName == null || groups.none { it.name == selectedGroupName }) {
            selectedGroupName = groups.firstOrNull { !it.name.equals("GLOBAL", ignoreCase = true) }?.name
                ?: groups.first().name
        }

        groups.forEach { group ->
            val chip = Chip(requireContext()).apply {
                text = group.name
                isCheckable = true
                isChecked = group.name == selectedGroupName
                setOnClickListener {
                    selectedGroupName = group.name
                    renderSelectedGroupNodes()
                }
            }
            binding.chipGroupProxyGroups.addView(chip)
        }
        renderSelectedGroupNodes()
    }

    private fun renderSelectedGroupNodes() {
        val group = groups.firstOrNull { it.name == selectedGroupName } ?: return
        val items = group.all.map { name ->
            nodeMap[name]?.copy(delayMs = ClashCoreManager.getCachedDelay(name))
                ?: ProxyNode(name = name, type = "Node", delayMs = ClashCoreManager.getCachedDelay(name))
        }
        binding.tvGroupSummary.text = "${group.name} (${group.type}) · 当前: ${group.now.ifBlank { "-" }} · 共 ${items.size} 个节点"
        adapter.submit(items, group.now)
    }

    private fun onSelectNode(node: ProxyNode) {
        val group = groups.firstOrNull { it.name == selectedGroupName } ?: return
        val prefs = FlClashApp.instance.prefs
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                ClashCoreManager.selectProxy(group.name, node.name)
            }.onSuccess {
                prefs.activeProfileId?.let { pid ->
                    prefs.saveSelectedProxy(pid, group.name, node.name)
                }
                ClashVpnService.updateCurrentProxyLabel("${group.name}: ${node.name}")
                groups = groups.map { if (it.name == group.name) it.copy(now = node.name) else it }
                if (isAdded) {
                    renderSelectedGroupNodes()
                }
            }.onFailure { err ->
                if (isAdded) {
                    Toast.makeText(requireContext(), "切换节点失败: ${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun testSingleNode(node: ProxyNode) {
        val testUrl = FlClashApp.instance.prefs.testUrl
        Toast.makeText(requireContext(), "正在测速: ${node.name}", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                ClashCoreManager.testDelay(node.name, testUrl, 5000L)
            }
            if (isAdded) renderSelectedGroupNodes()
        }
    }

    private fun testCurrentGroupDelays() {
        val group = groups.firstOrNull { it.name == selectedGroupName } ?: return
        delayJob?.cancel()
        val testUrl = FlClashApp.instance.prefs.testUrl
        binding.btnTestGroupDelay.isEnabled = false
        binding.btnTestGroupDelay.text = "测速中..."
        delayJob = viewLifecycleOwner.lifecycleScope.launch {
            // Limit concurrency to 8 for MT6752 thermal/CPU smoothness
            val semaphore = Semaphore(8)
            withContext(Dispatchers.IO) {
                coroutineScope {
                    group.all.map { proxyName ->
                        async {
                            semaphore.withPermit {
                                runCatching { ClashCoreManager.testDelay(proxyName, testUrl, 5000L) }
                            }
                        }
                    }.awaitAll()
                }
            }
            if (isAdded) {
                binding.btnTestGroupDelay.isEnabled = true
                binding.btnTestGroupDelay.text = "测速"
                renderSelectedGroupNodes()
            }
        }
    }

    override fun onDestroyView() {
        delayJob?.cancel()
        super.onDestroyView()
        _binding = null
    }

    private class ProxyNodeAdapter(
        private val onClick: (ProxyNode) -> Unit,
        private val onLongClick: (ProxyNode) -> Unit,
    ) : RecyclerView.Adapter<ProxyNodeAdapter.Holder>() {
        private var items: List<ProxyNode> = emptyList()
        private var activeName: String = ""

        fun submit(newItems: List<ProxyNode>, active: String) {
            items = newItems
            activeName = active
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = ItemProxyNodeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position], items[position].name == activeName, onClick, onLongClick)
        }

        class Holder(private val binding: ItemProxyNodeBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind(
                node: ProxyNode,
                selected: Boolean,
                onClick: (ProxyNode) -> Unit,
                onLongClick: (ProxyNode) -> Unit,
            ) {
                val ctx = binding.root.context
                binding.tvProxyName.text = node.name
                binding.tvProxyType.text = node.type
                val delay = node.delayMs
                when {
                    delay == null -> {
                        binding.tvProxyDelay.text = "--"
                        binding.tvProxyDelay.setTextColor(ContextCompat.getColor(ctx, R.color.m3e_on_surface_variant))
                    }
                    delay <= 0 -> {
                        binding.tvProxyDelay.text = "超时"
                        binding.tvProxyDelay.setTextColor(ContextCompat.getColor(ctx, R.color.delay_bad))
                    }
                    delay < 180 -> {
                        binding.tvProxyDelay.text = "${delay} ms"
                        binding.tvProxyDelay.setTextColor(ContextCompat.getColor(ctx, R.color.delay_good))
                    }
                    delay < 450 -> {
                        binding.tvProxyDelay.text = "${delay} ms"
                        binding.tvProxyDelay.setTextColor(ContextCompat.getColor(ctx, R.color.delay_medium))
                    }
                    else -> {
                        binding.tvProxyDelay.text = "${delay} ms"
                        binding.tvProxyDelay.setTextColor(ContextCompat.getColor(ctx, R.color.delay_bad))
                    }
                }

                if (selected) {
                    binding.cardProxyNode.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.m3e_primary_container))
                    binding.cardProxyNode.strokeColor = ContextCompat.getColor(ctx, R.color.m3e_primary)
                    binding.cardProxyNode.strokeWidth = 3
                } else {
                    binding.cardProxyNode.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.m3e_surface_card))
                    binding.cardProxyNode.strokeColor = ContextCompat.getColor(ctx, R.color.m3e_outline)
                    binding.cardProxyNode.strokeWidth = 1
                }

                binding.root.setOnClickListener {
                    MotionHelper.pulseClick(it, FlClashApp.instance.prefs.motionEnabled)
                    onClick(node)
                }
                binding.root.setOnLongClickListener {
                    onLongClick(node)
                    true
                }
            }
        }
    }
}
