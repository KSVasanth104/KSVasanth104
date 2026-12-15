package com.netblock.app

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.VpnService
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private data class AppEntry(val pkg: String, val label: String, val icon: Drawable?)

    private lateinit var masterSwitch: MaterialSwitch
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var statusCard: MaterialCardView
    private lateinit var search: EditText
    private lateinit var progress: ProgressBar
    private lateinit var empty: TextView
    private val adapter = AppAdapter()

    private var allApps: List<AppEntry> = emptyList()
    private var updatingSwitch = false

    private val statusListener: () -> Unit = { refreshStatus() }

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                Prefs.setEnabled(this, true)
                BlockerService.sync(this)
            } else {
                Prefs.setEnabled(this, false)
                Toast.makeText(this, R.string.need_permission, Toast.LENGTH_LONG).show()
            }
            refreshStatus()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        masterSwitch = findViewById(R.id.master_switch)
        statusTitle = findViewById(R.id.status_title)
        statusDetail = findViewById(R.id.status_detail)
        statusCard = findViewById(R.id.status_card)
        search = findViewById(R.id.search)
        progress = findViewById(R.id.progress)
        empty = findViewById(R.id.empty)

        val list = findViewById<RecyclerView>(R.id.app_list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        masterSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingSwitch) onMasterToggled(checked)
        }
        statusCard.setOnClickListener { masterSwitch.toggle() }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = applyFilter()
        })

        loadApps()
    }

    override fun onStart() {
        super.onStart()
        BlockerService.Status.addListener(statusListener)
        // Blocking was on but the VPN isn't running (e.g. after the app was force-stopped): restart it.
        if (Prefs.isEnabled(this) && !BlockerService.Status.running) {
            if (VpnService.prepare(this) == null) BlockerService.sync(this)
            else Prefs.setEnabled(this, false)
        }
        refreshStatus()
    }

    override fun onStop() {
        BlockerService.Status.removeListener(statusListener)
        super.onStop()
    }

    private fun onMasterToggled(on: Boolean) {
        if (!on) {
            Prefs.setEnabled(this, false)
            BlockerService.sync(this)
            refreshStatus()
            return
        }
        if (Prefs.blocked(this).isEmpty()) {
            Toast.makeText(this, R.string.choose_first, Toast.LENGTH_SHORT).show()
            refreshStatus()
            return
        }
        // Android asks once: "NetBlock wants to set up a VPN connection". Needed to block apps.
        val ask = VpnService.prepare(this)
        if (ask != null) {
            try {
                vpnPermission.launch(ask)
            } catch (e: Exception) {
                Toast.makeText(this, R.string.need_permission, Toast.LENGTH_LONG).show()
                refreshStatus()
            }
            return
        }
        Prefs.setEnabled(this, true)
        BlockerService.sync(this)
        refreshStatus()
    }

    private fun onAppToggled(pkg: String, block: Boolean) {
        Prefs.setBlocked(this, pkg, block)
        if (Prefs.isEnabled(this)) BlockerService.sync(this)
        refreshStatus()
    }

    private fun refreshStatus() {
        val enabled = Prefs.isEnabled(this)
        val chosen = Prefs.blocked(this).count { pkg -> allApps.isEmpty() || allApps.any { it.pkg == pkg } }
        val running = BlockerService.Status.running

        updatingSwitch = true
        masterSwitch.isChecked = enabled
        updatingSwitch = false

        when {
            enabled && running -> {
                val n = BlockerService.Status.appCount
                statusTitle.setText(R.string.status_on)
                statusDetail.text = resources.getQuantityString(R.plurals.status_on_detail, n, n)
                statusCard.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_on))
            }
            enabled && chosen == 0 -> {
                statusTitle.setText(R.string.status_on)
                statusDetail.setText(R.string.status_none_chosen)
                statusCard.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_off))
            }
            enabled -> {
                statusTitle.setText(R.string.status_starting)
                statusDetail.setText(R.string.status_starting_detail)
                statusCard.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_off))
            }
            else -> {
                statusTitle.setText(R.string.status_off)
                statusDetail.text = if (chosen == 0) getString(R.string.status_off_none)
                else resources.getQuantityString(R.plurals.status_off_detail, chosen, chosen)
                statusCard.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_off))
            }
        }
    }

    // ---- App list ----

    private fun loadApps() {
        progress.visibility = View.VISIBLE
        Thread {
            val pm = packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }
                .filter { it.packageName != packageName }
                .filter { hasInternet(pm, it.packageName) }
                .map { info ->
                    AppEntry(
                        pkg = info.packageName,
                        label = info.loadLabel(pm).toString(),
                        icon = try { info.loadIcon(pm) } catch (e: Exception) { null }
                    )
                }
            val blocked = Prefs.blocked(this)
            // Blocked apps first, then A–Z.
            val sorted = apps.sortedWith(
                compareBy<AppEntry> { it.pkg !in blocked }.thenBy { it.label.lowercase(Locale.getDefault()) }
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                allApps = sorted
                progress.visibility = View.GONE
                applyFilter()
                refreshStatus()
            }
        }.start()
    }

    /** Apps that can't use the internet at all aren't worth listing. */
    private fun hasInternet(pm: PackageManager, pkg: String): Boolean =
        pm.checkPermission(android.Manifest.permission.INTERNET, pkg) == PackageManager.PERMISSION_GRANTED

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase(Locale.getDefault())
        val shown = if (q.isEmpty()) allApps else allApps.filter {
            it.label.lowercase(Locale.getDefault()).contains(q) || it.pkg.contains(q)
        }
        adapter.submit(shown)
        empty.visibility = if (shown.isEmpty() && progress.visibility != View.VISIBLE) View.VISIBLE else View.GONE
    }

    private inner class AppAdapter : RecyclerView.Adapter<AppAdapter.Holder>() {
        private var items: List<AppEntry> = emptyList()

        fun submit(list: List<AppEntry>) {
            items = list
            notifyDataSetChanged()
        }

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.app_icon)
            val name: TextView = view.findViewById(R.id.app_name)
            val state: TextView = view.findViewById(R.id.app_state)
            val toggle: MaterialSwitch = view.findViewById(R.id.app_switch)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val app = items[position]
            val blocked = app.pkg in Prefs.blocked(this@MainActivity)
            holder.icon.setImageDrawable(app.icon)
            holder.name.text = app.label
            holder.state.setText(if (blocked) R.string.app_blocked else R.string.app_allowed)
            holder.state.setTextColor(
                ContextCompat.getColor(this@MainActivity, if (blocked) R.color.blocked_text else R.color.allowed_text)
            )
            holder.toggle.setOnCheckedChangeListener(null)
            holder.toggle.isChecked = blocked
            holder.toggle.contentDescription = getString(R.string.block_app, app.label)
            holder.toggle.setOnCheckedChangeListener { _, checked ->
                onAppToggled(app.pkg, checked)
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
            }
            holder.itemView.setOnClickListener { holder.toggle.toggle() }
        }
    }
}
