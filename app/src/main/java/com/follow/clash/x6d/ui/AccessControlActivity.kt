package com.follow.clash.x6d.ui

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.follow.clash.x6d.FlClashApp
import com.follow.clash.x6d.R
import com.follow.clash.x6d.databinding.ActivityAccessControlBinding
import com.follow.clash.x6d.databinding.ItemAppAccessBinding
import com.follow.clash.x6d.model.AccessControlMode
import com.follow.clash.x6d.model.AppInfoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AccessControlActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAccessControlBinding
    private var allApps: List<AppInfoItem> = emptyList()
    private val selectedPackages = mutableSetOf<String>()

    private val adapter = AppAccessAdapter { pkg, checked ->
        if (checked) selectedPackages.add(pkg) else selectedPackages.remove(pkg)
        FlClashApp.instance.prefs.accessControlPackages = selectedPackages.toSet()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAccessControlBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarAccess.setNavigationOnClickListener { finish() }
        setSupportActionBar(binding.toolbarAccess)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val prefs = FlClashApp.instance.prefs
        selectedPackages.addAll(prefs.accessControlPackages)

        binding.switchAccessEnable.isChecked = prefs.accessControlEnabled
        binding.switchAccessEnable.setOnCheckedChangeListener { _, checked ->
            prefs.accessControlEnabled = checked
        }

        val modeBtn = if (prefs.accessControlMode == AccessControlMode.ACCEPT_SELECTED) {
            R.id.btnModeAccept
        } else {
            R.id.btnModeReject
        }
        binding.toggleAccessMode.check(modeBtn)
        binding.toggleAccessMode.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            prefs.accessControlMode = if (id == R.id.btnModeAccept) {
                AccessControlMode.ACCEPT_SELECTED
            } else {
                AccessControlMode.REJECT_SELECTED
            }
        }

        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter
        binding.rvApps.itemAnimator = null

        binding.cbShowSystemApps.setOnCheckedChangeListener { _, _ -> applyFilter() }
        binding.etSearchApp.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = applyFilter()
            override fun afterTextChanged(s: Editable?) = Unit
        })

        loadInstalledApps()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun loadInstalledApps() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pm = packageManager
                pm.getInstalledApplications(0)
                    .filter { it.packageName != packageName }
                    .map { info ->
                        val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        AppInfoItem(
                            packageName = info.packageName,
                            label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName),
                            isSystem = isSys,
                            isSelected = selectedPackages.contains(info.packageName),
                        )
                    }
                    .sortedWith(compareByDescending<AppInfoItem> { it.isSelected }.thenBy { it.label.lowercase() })
            }
            allApps = loaded
            applyFilter()
        }
    }

    private fun applyFilter() {
        val q = binding.etSearchApp.text.toString().trim().lowercase()
        val showSystem = binding.cbShowSystemApps.isChecked
        val filtered = allApps
            .filter { showSystem || !it.isSystem }
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
            .map { it.copy(isSelected = selectedPackages.contains(it.packageName)) }
        adapter.submit(filtered)
    }

    private class AppAccessAdapter(
        private val onToggle: (String, Boolean) -> Unit,
    ) : RecyclerView.Adapter<AppAccessAdapter.Holder>() {
        private var items: List<AppInfoItem> = emptyList()

        fun submit(newItems: List<AppInfoItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = ItemAppAccessBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position], onToggle)
        }

        class Holder(private val binding: ItemAppAccessBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind(item: AppInfoItem, onToggle: (String, Boolean) -> Unit) {
                binding.tvAppLabel.text = item.label
                binding.tvAppPackage.text = item.packageName
                binding.cbAppSelected.setOnCheckedChangeListener(null)
                binding.cbAppSelected.isChecked = item.isSelected
                binding.cbAppSelected.setOnCheckedChangeListener { _, checked ->
                    onToggle(item.packageName, checked)
                }
                binding.root.setOnClickListener {
                    binding.cbAppSelected.toggle()
                }
            }
        }
    }
}
