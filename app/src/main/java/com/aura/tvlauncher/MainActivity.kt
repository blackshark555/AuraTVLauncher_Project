package com.aura.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: LinearLayout
    private lateinit var appsGrid: RecyclerView
    private lateinit var adapter: AppAdapter

    private val prefs by lazy { getSharedPreferences("aura_tv_prefs", Context.MODE_PRIVATE) }

    private val themeDrawables = listOf(
        R.drawable.bg_ocean,
        R.drawable.bg_obsidian,
        R.drawable.bg_emerald,
        R.drawable.bg_crimson
    )

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadApps()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootLayout = findViewById(R.id.rootLayout)
        appsGrid = findViewById(R.id.appsGrid)

        applySavedTheme()

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            openSafeSettings()
        }

        findViewById<Button>(R.id.btnWallpaper).setOnClickListener {
            showThemePicker()
        }

        adapter = AppAdapter(
            items = emptyList(),
            onClick = { launchApp(it) },
            onLongClick = { showAppOptions(it) }
        )

        val cols = computeOptimalColumns()
        appsGrid.layoutManager = GridLayoutManager(this, cols)
        appsGrid.setHasFixedSize(true)
        appsGrid.adapter = adapter
        loadApps()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    /** يحسب عدد الأعمدة المناسب تلقائياً لكل مقاسات التلفاز (720p مثل بعض أجهزة Iris/Condor حتى 4K) */
    private fun computeOptimalColumns(): Int {
        val dm = resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        return when {
            widthDp >= 1200f -> 6
            widthDp >= 860f -> 5
            widthDp >= 640f -> 4
            else -> 3
        }
    }

    private fun openSafeSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_SETTINGS),
            Intent(Settings.ACTION_WIFI_SETTINGS),
            Intent(Settings.ACTION_DISPLAY_SETTINGS)
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        Toast.makeText(this, getString(R.string.btn_settings), Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(pkgReceiver)
        } catch (_: Exception) {
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // منع الخروج من اللانشر الرئيسي بالضغط على زر الرجوع
    }

    private fun getPinnedSet(): MutableSet<String> {
        return prefs.getStringSet("pinned_apps", emptySet())?.toMutableSet() ?: mutableSetOf()
    }

    private fun togglePin(pkg: String) {
        val pinned = getPinnedSet()
        if (pinned.contains(pkg)) pinned.remove(pkg) else pinned.add(pkg)
        prefs.edit().putStringSet("pinned_apps", pinned).apply()
        loadApps()
    }

    private fun loadApps() {
        val pm = packageManager
        val pinned = getPinnedSet()
        val seen = mutableSetOf<String>()
        val list = mutableListOf<AppItem>()

        fun collectByCategory(category: String, isLeanback: Boolean) {
            try {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
                val resolved = pm.queryIntentActivities(intent, 0)
                for (ri in resolved) {
                    val pkg = ri.activityInfo.packageName
                    if (pkg == packageName || !seen.add(pkg)) continue
                    val label = try {
                        ri.loadLabel(pm).toString()
                    } catch (_: Exception) {
                        pkg
                    }
                    val icon = try {
                        ri.loadIcon(pm)
                    } catch (_: Exception) {
                        ContextCompat.getDrawable(this, R.drawable.ic_launcher_aura) ?: continue
                    }
                    list.add(AppItem(pkg, label, icon, pinned.contains(pkg), isLeanback))
                }
            } catch (_: Exception) {
            }
        }

        // جلب تطبيقات التلفاز أولاً ثم تطبيقات Android العادية (مهم لأجهزة Iris/Condor/Box)
        collectByCategory(Intent.CATEGORY_LEANBACK_LAUNCHER, true)
        collectByCategory(Intent.CATEGORY_LAUNCHER, false)

        val sorted = list.sortedWith(
            compareByDescending<AppItem> { it.isPinned }
                .thenByDescending { it.isLeanback }
                .thenBy { it.label.lowercase() }
        )
        adapter.updateData(sorted)
    }

    private fun launchApp(item: AppItem) {
        val pm = packageManager
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            pm.getLeanbackLaunchIntentForPackage(item.packageName)
                ?: pm.getLaunchIntentForPackage(item.packageName)
        } else {
            pm.getLaunchIntentForPackage(item.packageName)
        }
        if (intent != null) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(this, item.label, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showAppOptions(item: AppItem) {
        val pinLabel = if (item.isPinned) getString(R.string.dialog_unpin) else getString(R.string.dialog_pin)
        val options = arrayOf(
            getString(R.string.dialog_open),
            pinLabel,
            getString(R.string.dialog_info)
        )
        AlertDialog.Builder(this)
            .setTitle(item.label)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> launchApp(item)
                    1 -> togglePin(item.packageName)
                    2 -> {
                        try {
                            val infoIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${item.packageName}")
                            }
                            startActivity(infoIntent)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            .show()
    }

    private fun applySavedTheme() {
        val idx = prefs.getInt("theme_idx", 0).coerceIn(0, themeDrawables.lastIndex)
        rootLayout.setBackgroundResource(themeDrawables[idx])
    }

    private fun showThemePicker() {
        val names = arrayOf(
            getString(R.string.theme_ocean),
            getString(R.string.theme_obsidian),
            getString(R.string.theme_emerald),
            getString(R.string.theme_crimson)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.wallpaper_title))
            .setItems(names) { _, which ->
                prefs.edit().putInt("theme_idx", which).apply()
                applySavedTheme()
            }
            .show()
    }
}
