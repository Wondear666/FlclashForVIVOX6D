package com.follow.clash.x6d.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.follow.clash.x6d.R
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.databinding.ActivityLogsBinding
import com.follow.clash.x6d.databinding.ItemLogEntryBinding
import com.follow.clash.x6d.model.CoreLogEntry
import com.follow.clash.x6d.util.FormatUtils
import kotlinx.coroutines.launch

class LogsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLogsBinding
    private val adapter = LogAdapter()
    private var latestLogs: List<CoreLogEntry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbarLogs)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.rvLogs.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.rvLogs.adapter = adapter
        binding.rvLogs.itemAnimator = null

        binding.btnClearLogs.setOnClickListener {
            ClashCoreManager.clearLogs()
        }

        binding.etLogFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = renderFiltered()
            override fun afterTextChanged(s: Editable?) = Unit
        })

        lifecycleScope.launch {
            runCatching { ClashCoreManager.startLogs() }
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ClashCoreManager.logs.collect { list ->
                    latestLogs = list
                    renderFiltered()
                }
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun renderFiltered() {
        val q = binding.etLogFilter.text.toString().trim().lowercase()
        val filtered = if (q.isEmpty()) {
            latestLogs
        } else {
            latestLogs.filter { it.payload.lowercase().contains(q) || it.level.lowercase().contains(q) }
        }
        adapter.submit(filtered)
        if (filtered.isNotEmpty()) {
            binding.rvLogs.scrollToPosition(filtered.size - 1)
        }
    }

    private class LogAdapter : RecyclerView.Adapter<LogAdapter.Holder>() {
        private var items: List<CoreLogEntry> = emptyList()

        fun submit(newItems: List<CoreLogEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = ItemLogEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        class Holder(private val binding: ItemLogEntryBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind(entry: CoreLogEntry) {
                val ctx = binding.root.context
                val ts = FormatUtils.formatTimestamp(entry.timestamp)
                binding.tvLogLine.text = "[$ts][${entry.level.uppercase()}] ${entry.payload}"
                val colorRes = when (entry.level.lowercase()) {
                    "error" -> R.color.delay_bad
                    "warning", "warn" -> R.color.delay_medium
                    else -> R.color.m3e_on_surface
                }
                binding.tvLogLine.setTextColor(ContextCompat.getColor(ctx, colorRes))
            }
        }
    }
}
