package com.aura.tvlauncher

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.media.MediaPlayer
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: View
    private lateinit var reelsContainer: LinearLayout
    private lateinit var focusedAppTitle: TextView
    private lateinit var nextPrayerText: TextView
    private lateinit var adhanBanner: TextView

    private val reelViews = mutableListOf<VaultReelView>()
    private val prefs by lazy { getSharedPreferences("aura_tv_v2", Context.MODE_PRIVATE) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var lastAdhanTriggeredKey = ""

    private data class GlassTheme(val drawable: Int, val accentHex: String, val fillHex: String)

    private val themes = listOf(
        GlassTheme(R.drawable.bg_ocean,    "#38BDF8", "#0B2E52"),
        GlassTheme(R.drawable.bg_obsidian, "#22D3EE", "#0B3040"),
        GlassTheme(R.drawable.bg_emerald,  "#10B981", "#094A38"),
        GlassTheme(R.drawable.bg_crimson,  "#FB7185", "#541428"),
        GlassTheme(R.drawable.bg_gold,     "#FBBF24", "#4F380E")
    )

    private val muezzinUrls = listOf(
        "https://www.islamcan.com/audio/adhan/azan1.mp3", // مكة
        "https://www.islamcan.com/audio/adhan/azan2.mp3", // المدينة
        "https://www.islamcan.com/audio/adhan/azan3.mp3", // القدس
        ""                                                 // صامت
    )

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadApps()
        }
    }

    private val prayerTick = object : Runnable {
        override fun run() {
            updateNextPrayerUIAndCheckAdhan()
            uiHandler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootLayout = findViewById(R.id.rootLayout)
        reelsContainer = findViewById(R.id.reelsContainer)
        focusedAppTitle = findViewById(R.id.focusedAppTitle)
        nextPrayerText = findViewById(R.id.nextPrayerText)
        adhanBanner = findViewById(R.id.adhanBanner)

        findViewById<Button>(R.id.btnSources).setOnClickListener { showSourcesDialog() }
        findViewById<Button>(R.id.btnPrayer).setOnClickListener { showPrayerDialog() }
        findViewById<Button>(R.id.btnWallpaper).setOnClickListener { showThemePicker() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { openSafeSettings() }
        adhanBanner.setOnClickListener { stopAdhan() }

        applySavedTheme()
        loadApps()
        fetchPrayerTimesAsync()
        uiHandler.post(prayerTick)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacks(prayerTick)
        stopAdhan()
        try {
            unregisterReceiver(pkgReceiver)
        } catch (_: Exception) {
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (adhanBanner.visibility == View.VISIBLE) {
            stopAdhan()
        }
    }

    private fun currentTheme(): GlassTheme {
        val idx = prefs.getInt("theme_idx", 0).coerceIn(0, themes.lastIndex)
        return themes[idx]
    }

    private fun applySavedTheme() {
        val th = currentTheme()
        rootLayout.setBackgroundResource(th.drawable)
        val acc = Color.parseColor(th.accentHex)
        val fill = Color.parseColor(th.fillHex)
        nextPrayerText.setTextColor(acc)
        for (rv in reelViews) {
            rv.updateTheme(acc, fill)
        }
    }

    private fun showThemePicker() {
        val names = arrayOf(
            getString(R.string.theme_ocean),
            getString(R.string.theme_obsidian),
            getString(R.string.theme_emerald),
            getString(R.string.theme_crimson),
            getString(R.string.theme_gold)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.wallpaper_title))
            .setItems(names) { _, which ->
                prefs.edit().putInt("theme_idx", which).apply()
                applySavedTheme()
            }
            .show()
    }

    // ─── حساب عدد البكرات تلقائياً حسب عرض شاشة التلفاز ───
    private fun computeReelCount(appCount: Int): Int {
        if (appCount <= 0) return 0
        val dm = resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        val ideal = when {
            widthDp < 620f -> 3
            widthDp < 780f -> 4
            widthDp < 1000f -> 5
            widthDp < 1250f -> 6
            else -> 7
        }
        return minOf(ideal, appCount)
    }

    private fun buildVaultReels(apps: List<AppItem>) {
        reelsContainer.removeAllViews()
        reelViews.clear()
        val reelCount = computeReelCount(apps.size)
        if (reelCount == 0) {
            focusedAppTitle.text = ""
            return
        }

        // توزيع التطبيقات بالتساوي على البكرات المستقلة
        val buckets = List(reelCount) { mutableListOf<AppItem>() }
        for ((index, app) in apps.withIndex()) {
            buckets[index % reelCount].add(app)
        }

        val th = currentTheme()
        val acc = Color.parseColor(th.accentHex)
        val fill = Color.parseColor(th.fillHex)
        val dividerW = (4 * resources.displayMetrics.density).toInt().coerceAtLeast(3)

        for (r in 0 until reelCount) {
            val rv = VaultReelView(this).apply {
                id = View.generateViewId()
                items = buckets[r]
                updateTheme(acc, fill)
                onAppFocused = { item -> focusedAppTitle.text = item.label }
                onAppLaunch = { item -> launchApp(item) }
                onAppOptions = { item -> showAppOptions(item) }
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            reelsContainer.addView(rv, lp)
            reelViews.add(rv)

            if (r < reelCount - 1) {
                val div = View(this).apply {
                    setBackgroundResource(R.drawable.vault_ring_divider)
                }
                reelsContainer.addView(div, LinearLayout.LayoutParams(dividerW, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }

        // ربط تنقل الأسهم يمين/يسار بين البكرات وترك فوق/تحت لدوران كل بكرة وحدها
        val topFocusTarget = R.id.btnSources
        for (r in reelViews.indices) {
            val rv = reelViews[r]
            val prevId = if (r > 0) reelViews[r - 1].id else reelViews.last().id
            val nextId = if (r < reelViews.lastIndex) reelViews[r + 1].id else reelViews.first().id
            rv.nextFocusLeftId = prevId
            rv.nextFocusRightId = nextId
            rv.nextFocusUpId = rv.id
            rv.nextFocusDownId = rv.id
            if (r == reelViews.size / 2) {
                // إبقاء الوصول لأزرار الأعلى سلساً عند التنقل بزر العودة
                findViewById<Button>(topFocusTarget).nextFocusDownId = rv.id
            }
        }

        // تركيز البكرة الوسطى افتراضياً لعرض التطبيق الأوسط فوراً
        val midIdx = reelViews.size / 2
        reelViews[midIdx].post {
            reelViews[midIdx].requestFocus()
            reelViews[midIdx].currentApp()?.let { focusedAppTitle.text = it.label }
        }
    }

    // ─── المصادر: HDMI / USB / Live TV ───
    private fun showSourcesDialog() {
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                val tvMgr = getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
                val inputs = tvMgr?.tvInputList.orEmpty()
                for (inp in inputs) {
                    val label = inp.loadLabel(this)?.toString() ?: continue
                    val id = inp.id
                    labels.add(label)
                    actions.add {
                        try {
                            val uri = TvContract.buildChannelUriForPassthroughInput(id)
                            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(intent)
                        } catch (_: Exception) {
                            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        labels.add(getString(R.string.src_usb))
        actions.add { openUsbOrFiles() }

        labels.add(getString(R.string.src_livetv))
        actions.add {
            val tvIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            val resolved = packageManager.queryIntentActivities(tvIntent, 0)
            val live = resolved.firstOrNull {
                val p = it.activityInfo.packageName.lowercase()
                p.contains("livetv") || p.contains("tvinput") || p.contains("channels")
            }
            if (live != null) {
                val li = packageManager.getLeanbackLaunchIntentForPackage(live.activityInfo.packageName)
                    ?: packageManager.getLaunchIntentForPackage(live.activityInfo.packageName)
                if (li != null) try { startActivity(li) } catch (_: Exception) {}
            } else {
                Toast.makeText(this, getString(R.string.src_none), Toast.LENGTH_SHORT).show()
            }
        }

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.sources_title))
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    private fun openUsbOrFiles() {
        val candidates = listOf(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
            Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in candidates) {
            try {
                startActivity(i)
                return
            } catch (_: Exception) {
            }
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
    }

    // ─── إدارة التطبيقات والتثبيت ───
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

        fun collect(category: String, isLeanback: Boolean) {
            try {
                val resolved = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
                for (ri in resolved) {
                    val pkg = ri.activityInfo.packageName
                    if (pkg == packageName || !seen.add(pkg)) continue
                    val label = try { ri.loadLabel(pm).toString() } catch (_: Exception) { pkg }
                    val icon = try { ri.loadIcon(pm) } catch (_: Exception) {
                        ContextCompat.getDrawable(this, R.drawable.ic_launcher_aura) ?: continue
                    }
                    list.add(AppItem(pkg, label, icon, pinned.contains(pkg), isLeanback))
                }
            } catch (_: Exception) {
            }
        }

        collect(Intent.CATEGORY_LEANBACK_LAUNCHER, true)
        collect(Intent.CATEGORY_LAUNCHER, false)

        val sorted = list.sortedWith(
            compareByDescending<AppItem> { it.isPinned }
                .thenByDescending { it.isLeanback }
                .thenBy { it.label.lowercase() }
        )
        buildVaultReels(sorted)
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
            }
        }
    }

    private fun showAppOptions(item: AppItem) {
        val pinLabel = if (item.isPinned) getString(R.string.dialog_unpin) else getString(R.string.dialog_pin)
        AlertDialog.Builder(this)
            .setTitle(item.label)
            .setItems(arrayOf(getString(R.string.dialog_open), pinLabel, getString(R.string.dialog_info))) { _, w ->
                when (w) {
                    0 -> launchApp(item)
                    1 -> togglePin(item.packageName)
                    2 -> try {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${item.packageName}")
                        })
                    } catch (_: Exception) {}
                }
            }
            .show()
    }

    // ─── مواقيت الصلاة حسب البلد + اختيار المؤذن والأذان ───
    private fun fetchPrayerTimesAsync() {
        val city = prefs.getString("prayer_city", "Algiers") ?: "Algiers"
        val country = prefs.getString("prayer_country", "Algeria") ?: "Algeria"
        thread {
            try {
                val c = URLEncoder.encode(city, "UTF-8")
                val co = URLEncoder.encode(country, "UTF-8")
                val url = URL("https://api.aladhan.com/v1/timingsByCity?city=$c&country=$co&method=19")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                val body = conn.inputStream.bufferedReader().readText()
                conn.disconnect()
                val timings = JSONObject(body).getJSONObject("data").getJSONObject("timings")
                prefs.edit()
                    .putString("pt_fajr", timings.getString("Fajr").take(5))
                    .putString("pt_dhuhr", timings.getString("Dhuhr").take(5))
                    .putString("pt_asr", timings.getString("Asr").take(5))
                    .putString("pt_maghrib", timings.getString("Maghrib").take(5))
                    .putString("pt_isha", timings.getString("Isha").take(5))
                    .apply()
                uiHandler.post { updateNextPrayerUIAndCheckAdhan() }
            } catch (_: Exception) {
                uiHandler.post { updateNextPrayerUIAndCheckAdhan() }
            }
        }
    }

    private fun prayerList(): List<Pair<String, String>> {
        return listOf(
            getString(R.string.fajr) to (prefs.getString("pt_fajr", "") ?: ""),
            getString(R.string.dhuhr) to (prefs.getString("pt_dhuhr", "") ?: ""),
            getString(R.string.asr) to (prefs.getString("pt_asr", "") ?: ""),
            getString(R.string.maghrib) to (prefs.getString("pt_maghrib", "") ?: ""),
            getString(R.string.isha) to (prefs.getString("pt_isha", "") ?: "")
        )
    }

    private fun updateNextPrayerUIAndCheckAdhan() {
        val list = prayerList().filter { it.second.contains(":") }
        if (list.isEmpty()) {
            nextPrayerText.text = prefs.getString("prayer_city", "Algeria") ?: ""
            return
        }
        val now = SimpleDateFormat("HH:mm", Locale.US).format(Calendar.getInstance().time)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)
        val next = list.firstOrNull { it.second > now } ?: list.first()
        nextPrayerText.text = "${next.first} ${next.second}"

        val hit = list.firstOrNull { it.second == now }
        if (hit != null) {
            val key = "$today-${hit.first}"
            if (key != lastAdhanTriggeredKey) {
                lastAdhanTriggeredKey = key
                triggerAdhan(hit.first, hit.second)
            }
        }
    }

    private fun triggerAdhan(prayerName: String, timeStr: String) {
        adhanBanner.text = "${getString(R.string.prayer_time_now)} · $prayerName ($timeStr)"
        adhanBanner.visibility = View.VISIBLE

        val enabled = prefs.getBoolean("adhan_enabled", true)
        val mIdx = prefs.getInt("muezzin_idx", 0).coerceIn(0, muezzinUrls.lastIndex)
        val customUri = prefs.getString("custom_adhan_uri", "") ?: ""
        val src = if (customUri.isNotEmpty()) customUri else muezzinUrls[mIdx]

        if (enabled && src.isNotEmpty()) {
            stopAdhan(hideBanner = false)
            try {
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(this@MainActivity, Uri.parse(src))
                    setOnPreparedListener { it.start() }
                    setOnCompletionListener { stopAdhan() }
                    setOnErrorListener { _, _, _ -> true }
                    prepareAsync()
                }
            } catch (_: Exception) {
            }
        } else {
            uiHandler.postDelayed({ adhanBanner.visibility = View.GONE }, 20_000L)
        }
    }

    private fun stopAdhan(hideBanner: Boolean = true) {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        if (hideBanner) adhanBanner.visibility = View.GONE
    }

    private fun showPrayerDialog() {
        val city = prefs.getString("prayer_city", "Algiers") ?: "Algiers"
        val country = prefs.getString("prayer_country", "Algeria") ?: "Algeria"
        val times = prayerList().joinToString("\n") { "${it.first}:  ${if (it.second.isEmpty()) "--:--" else it.second}" }
        val adhanOn = prefs.getBoolean("adhan_enabled", true)

        val options = arrayOf(
            getString(R.string.prayer_location),
            getString(R.string.prayer_muezzin),
            if (adhanOn) getString(R.string.prayer_adhan_on) else getString(R.string.prayer_adhan_off),
            getString(R.string.prayer_custom_mp3)
        )
        AlertDialog.Builder(this)
            .setTitle("${getString(R.string.prayer_title)} ($city, $country)")
            .setMessage(times)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showLocationInputDialog()
                    1 -> showMuezzinPicker()
                    2 -> {
                        prefs.edit().putBoolean("adhan_enabled", !adhanOn).apply()
                        showPrayerDialog()
                    }
                    3 -> {
                        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "audio/*"
                        }
                        try { startActivityForResult(pick, 707) } catch (_: Exception) {}
                    }
                }
            }
            .show()
    }

    private fun showLocationInputDialog() {
        val presets = arrayOf(
            "Djemorah, Algeria",
            "Biskra, Algeria",
            "Algiers, Algeria",
            "Oran, Algeria",
            "Constantine, Algeria",
            "Tunis, Tunisia",
            "Casablanca, Morocco",
            "Cairo, Egypt",
            "Makkah, Saudi Arabia",
            "Custom..."
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.prayer_location))
            .setItems(presets) { _, which ->
                if (which == presets.lastIndex) {
                    val box = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(32, 16, 32, 8)
                    }
                    val etCity = EditText(this).apply { hint = "City (e.g. Djemorah)" }
                    val etCountry = EditText(this).apply { hint = "Country (e.g. Algeria)" }
                    box.addView(etCity)
                    box.addView(etCountry)
                    AlertDialog.Builder(this)
                        .setTitle(getString(R.string.prayer_location))
                        .setView(box)
                        .setPositiveButton("OK") { _, _ ->
                            val c = etCity.text.toString().trim().ifEmpty { "Algiers" }
                            val co = etCountry.text.toString().trim().ifEmpty { "Algeria" }
                            prefs.edit().putString("prayer_city", c).putString("prayer_country", co).apply()
                            fetchPrayerTimesAsync()
                        }
                        .show()
                } else {
                    val parts = presets[which].split(",").map { it.trim() }
                    prefs.edit().putString("prayer_city", parts[0]).putString("prayer_country", parts[1]).apply()
                    nextPrayerText.text = getString(R.string.prayer_loading)
                    fetchPrayerTimesAsync()
                }
            }
            .show()
    }

    private fun showMuezzinPicker() {
        val names = arrayOf(
            getString(R.string.muezzin_makkah),
            getString(R.string.muezzin_madinah),
            getString(R.string.muezzin_quds),
            getString(R.string.muezzin_silent)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.prayer_muezzin))
            .setItems(names) { _, which ->
                prefs.edit().putInt("muezzin_idx", which).putString("custom_adhan_uri", "").apply()
                Toast.makeText(this, names[which], Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 707 && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            prefs.edit().putString("custom_adhan_uri", uri.toString()).putBoolean("adhan_enabled", true).apply()
            Toast.makeText(this, getString(R.string.prayer_muezzin), Toast.LENGTH_SHORT).show()
        }
    }
}
