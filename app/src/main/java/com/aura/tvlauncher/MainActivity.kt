package com.aura.tvlauncher

import android.app.Activity
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: View
    private lateinit var bgVideoView: TextureView
    private lateinit var bgImageView: ImageView
    private lateinit var scrimTop: View
    private lateinit var scrimBottom: View
    private lateinit var reelsContainer: LinearLayout
    private lateinit var focusedAppTitle: TextView
    private lateinit var clockTimeText: TextClock
    private lateinit var clockDateText: TextClock
    private lateinit var nextPrayerText: TextView
    private lateinit var hintText: TextView
    private lateinit var adhanBanner: TextView
    private lateinit var topButtons: List<Button>

    private val reelViews = mutableListOf<VaultReelView>()
    private var currentApps: List<AppItem> = emptyList()
    private var lastFocusedReelIndex = 0

    private val prefs by lazy { getSharedPreferences("aura_tv_v2", Context.MODE_PRIVATE) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private var adhanPlayer: MediaPlayer? = null
    private var bgVideoPlayer: MediaPlayer? = null
    private var bgSurface: Surface? = null
    private var lastAdhanTriggeredKey = ""

    private var activeAccentColor: Int = Color.parseColor("#38BDF8")
    private var activeTextColor: Int = Color.WHITE

    private data class GlassTheme(val drawable: Int, val accentHex: String, val textHex: String)

    private val themes = listOf(
        GlassTheme(R.drawable.bg_ocean,    "#38BDF8", "#FFFFFF"),
        GlassTheme(R.drawable.bg_obsidian, "#22D3EE", "#F8FAFC"),
        GlassTheme(R.drawable.bg_emerald,  "#34D399", "#F0FDF4"),
        GlassTheme(R.drawable.bg_crimson,  "#FB7185", "#FFF1F2"),
        GlassTheme(R.drawable.bg_gold,     "#FBBF24", "#FFFBEB")
    )

    private val muezzinUrls = listOf(
        "https://www.islamcan.com/audio/adhan/azan1.mp3",
        "https://www.islamcan.com/audio/adhan/azan2.mp3",
        "https://www.islamcan.com/audio/adhan/azan3.mp3",
        ""
    )

    private val REQ_ADHAN_MP3 = 707
    private val REQ_BG_IMAGE = 708
    private val REQ_BG_VIDEO = 709
    private val REQ_INSTALL_APK = 710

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
        bgVideoView = findViewById(R.id.bgVideoView)
        bgImageView = findViewById(R.id.bgImageView)
        scrimTop = findViewById(R.id.scrimTop)
        scrimBottom = findViewById(R.id.scrimBottom)
        reelsContainer = findViewById(R.id.reelsContainer)
        focusedAppTitle = findViewById(R.id.focusedAppTitle)
        clockTimeText = findViewById(R.id.clockTimeText)
        clockDateText = findViewById(R.id.clockDateText)
        nextPrayerText = findViewById(R.id.nextPrayerText)
        hintText = findViewById(R.id.hintText)
        adhanBanner = findViewById(R.id.adhanBanner)

        val btnSources = findViewById<Button>(R.id.btnSources)
        val btnPrayer = findViewById<Button>(R.id.btnPrayer)
        val btnWallpaper = findViewById<Button>(R.id.btnWallpaper)
        val btnSettings = findViewById<Button>(R.id.btnSettings)
        topButtons = listOf(btnSources, btnPrayer, btnWallpaper, btnSettings)

        btnSources.setOnClickListener { showSourcesDialog() }
        btnPrayer.setOnClickListener { showPrayerDialog() }
        btnWallpaper.setOnClickListener { showWallpaperAndThemeMenu() }
        btnSettings.setOnClickListener { showAuraSettingsMenu() }
        adhanBanner.setOnClickListener { stopAdhan() }

        wireTopButtons()
        setupVideoTextureListener()
        applySavedBackgroundAndTheme()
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

    private fun wireTopButtons() {
        for (btn in topButtons) {
            btn.setOnFocusChangeListener { v, hasFocus ->
                val b = v as Button
                b.setTextColor(if (hasFocus) activeAccentColor else activeTextColor)
                b.animate().scaleX(if (hasFocus) 1.12f else 1f).scaleY(if (hasFocus) 1.12f else 1f).setDuration(130).start()
            }
            btn.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_BACK)
                ) {
                    focusReels()
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun focusTopBar() {
        topButtons.firstOrNull()?.requestFocus()
    }

    private fun focusReels() {
        if (reelViews.isEmpty()) return
        val idx = lastFocusedReelIndex.coerceIn(0, reelViews.lastIndex)
        reelViews[idx].requestFocus()
        reelViews[idx].currentApp()?.let { focusedAppTitle.text = it.label }
    }

    private fun setupVideoTextureListener() {
        bgVideoView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                bgSurface = Surface(surface)
                val vUri = prefs.getString("bg_video_uri", "") ?: ""
                if (vUri.isNotEmpty()) startBackgroundVideo(Uri.parse(vUri))
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                stopBackgroundVideo()
                bgSurface?.release()
                bgSurface = null
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    override fun onResume() {
        super.onResume()
        try { bgVideoPlayer?.start() } catch (_: Exception) {}
    }

    override fun onPause() {
        super.onPause()
        try { bgVideoPlayer?.pause() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacks(prayerTick)
        stopAdhan()
        stopBackgroundVideo()
        try { unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (adhanBanner.visibility == View.VISIBLE) {
            stopAdhan()
            return
        }
        val inTopBar = topButtons.any { it.hasFocus() }
        if (inTopBar) {
            focusReels()
        } else {
            focusTopBar()
        }
    }

    // ─── الخلفية (فيديو متحرك / صورة / ثيم جاهز) وتكييف الألوان والظل ───
    private fun applySavedBackgroundAndTheme() {
        val videoUri = prefs.getString("bg_video_uri", "") ?: ""
        val imageUri = prefs.getString("bg_image_uri", "") ?: ""

        if (videoUri.isNotEmpty()) {
            bgImageView.visibility = View.GONE
            bgVideoView.visibility = View.VISIBLE
            if (bgSurface != null) startBackgroundVideo(Uri.parse(videoUri))
            extractAdaptiveColorsFromVideo(Uri.parse(videoUri))
            return
        }

        stopBackgroundVideo()
        bgVideoView.visibility = View.GONE

        if (imageUri.isNotEmpty()) {
            try {
                val uri = Uri.parse(imageUri)
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream)
                    if (bmp != null) {
                        bgImageView.setImageBitmap(bmp)
                        bgImageView.visibility = View.VISIBLE
                        applyAdaptiveColorsFromBitmap(bmp)
                        return
                    }
                }
            } catch (_: Exception) {
            }
        }

        bgImageView.visibility = View.GONE
        val idx = prefs.getInt("theme_idx", 0).coerceIn(0, themes.lastIndex)
        val th = themes[idx]
        rootLayout.setBackgroundResource(th.drawable)
        applyColors(Color.parseColor(th.accentHex), Color.parseColor(th.textHex), isLightBg = false)
    }

    private fun startBackgroundVideo(uri: Uri) {
        val s = bgSurface ?: return
        stopBackgroundVideo()
        try {
            bgVideoPlayer = MediaPlayer().apply {
                setSurface(s)
                setDataSource(this@MainActivity, uri)
                isLooping = true
                setVolume(0f, 0f)
                setOnPreparedListener { it.start() }
                setOnErrorListener { _, _, _ -> true }
                prepareAsync()
            }
        } catch (_: Exception) {
        }
    }

    private fun stopBackgroundVideo() {
        try {
            bgVideoPlayer?.stop()
            bgVideoPlayer?.release()
        } catch (_: Exception) {
        }
        bgVideoPlayer = null
    }

    private fun extractAdaptiveColorsFromVideo(uri: Uri) {
        thread {
            try {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(this, uri)
                val frame = mmr.getFrameAtTime(1_000_000)
                mmr.release()
                if (frame != null) {
                    uiHandler.post { applyAdaptiveColorsFromBitmap(frame) }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun applyAdaptiveColorsFromBitmap(bmp: Bitmap) {
        val small = Bitmap.createScaledBitmap(bmp, 16, 9, true)
        var rSum = 0L; var gSum = 0L; var bSum = 0L; var n = 0
        for (y in 0 until small.height) {
            for (x in 0 until small.width) {
                val px = small.getPixel(x, y)
                rSum += Color.red(px); gSum += Color.green(px); bSum += Color.blue(px)
                n++
            }
        }
        small.recycle()
        val r = (rSum / n).toInt()
        val g = (gSum / n).toInt()
        val b = (bSum / n).toInt()
        val lum = (0.299 * r + 0.587 * g + 0.114 * b)
        val isLight = lum > 165
        val hsv = FloatArray(3)
        Color.RGBToHSV(r, g, b, hsv)
        hsv[1] = hsv[1].coerceAtLeast(0.60f)
        hsv[2] = if (isLight) 0.42f else 0.96f
        val accent = Color.HSVToColor(hsv)
        val textCol = if (isLight) Color.parseColor("#0F172A") else Color.WHITE
        applyColors(accent, textCol, isLightBg = isLight)
    }

    private fun applyColors(accent: Int, textColor: Int, isLightBg: Boolean) {
        activeAccentColor = accent
        activeTextColor = textColor

        // تبديل الظل والتدرج تلقائياً: هالة بيضاء ناعمة للخلفية الفاتحة / ظل داكن للخلفية الداكنة
        val shadowColor = if (isLightBg) Color.argb(235, 255, 255, 255) else Color.argb(215, 0, 0, 0)
        val shadowRadius = if (isLightBg) 8f else 6f
        scrimTop.setBackgroundResource(if (isLightBg) R.drawable.scrim_top_light else R.drawable.scrim_top)
        scrimBottom.setBackgroundResource(if (isLightBg) R.drawable.scrim_bottom_light else R.drawable.scrim_bottom)

        clockTimeText.setTextColor(textColor)
        clockTimeText.setShadowLayer(shadowRadius, 0f, 1.5f, shadowColor)

        clockDateText.setTextColor(textColor)
        clockDateText.setShadowLayer(shadowRadius, 0f, 1f, shadowColor)

        nextPrayerText.setTextColor(accent)
        nextPrayerText.setShadowLayer(shadowRadius, 0f, 1f, shadowColor)

        focusedAppTitle.setTextColor(textColor)
        focusedAppTitle.setShadowLayer(shadowRadius, 0f, 1.5f, shadowColor)

        hintText.setTextColor(Color.argb(180, Color.red(textColor), Color.green(textColor), Color.blue(textColor)))
        hintText.setShadowLayer(4f, 0f, 1f, shadowColor)

        for (btn in topButtons) {
            btn.setTextColor(if (btn.hasFocus()) accent else textColor)
            btn.setShadowLayer(shadowRadius, 0f, 1f, shadowColor)
        }
        for (rv in reelViews) {
            rv.updateAccent(accent)
        }
    }

    private fun showWallpaperAndThemeMenu() {
        val options = arrayOf(
            getString(R.string.wp_pick_image),
            getString(R.string.wp_pick_video),
            getString(R.string.theme_ocean),
            getString(R.string.theme_obsidian),
            getString(R.string.theme_emerald),
            getString(R.string.theme_crimson),
            getString(R.string.theme_gold),
            getString(R.string.wp_reset)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.wallpaper_title))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickDocument("image/*", REQ_BG_IMAGE)
                    1 -> pickDocument("video/*", REQ_BG_VIDEO)
                    in 2..6 -> {
                        prefs.edit()
                            .putInt("theme_idx", which - 2)
                            .putString("bg_image_uri", "")
                            .putString("bg_video_uri", "")
                            .apply()
                        applySavedBackgroundAndTheme()
                    }
                    7 -> {
                        prefs.edit()
                            .putString("bg_image_uri", "")
                            .putString("bg_video_uri", "")
                            .apply()
                        applySavedBackgroundAndTheme()
                    }
                }
            }
            .show()
    }

    private fun pickDocument(mime: String, requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
        }
        try {
            startActivityForResult(intent, requestCode)
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.src_none), Toast.LENGTH_SHORT).show()
        }
    }

    // ─── إعدادات Aura TV المستقلة + أدوات متقدمة (Root / ADB / الذاكرة) ───
    private fun showAuraSettingsMenu() {
        val items = arrayOf(
            getString(R.string.set_manage_apps),
            getString(R.string.set_install_apk),
            getString(R.string.set_wallpaper),
            getString(R.string.set_prayer),
            getString(R.string.set_reel_count),
            getString(R.string.set_power_tools),
            getString(R.string.set_system_settings)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.settings_title))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showManageAppsDialog()
                    1 -> pickDocument("application/vnd.android.package-archive", REQ_INSTALL_APK)
                    2 -> showWallpaperAndThemeMenu()
                    3 -> showPrayerDialog()
                    4 -> showReelCountPicker()
                    5 -> showPowerToolsMenu()
                    6 -> openSystemSettings()
                }
            }
            .show()
    }

    // ─── فحص الروت وتنفيذ الأوامر الآمنة ───
    private fun isDeviceRooted(): Boolean {
        val paths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su",
            "/system/su", "/system/app/Superuser.apk", "/data/local/su"
        )
        if (paths.any { File(it).exists() }) return true
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("which", "su"))
            val out = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            out.isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    private fun runSuCommand(cmd: String, onDone: (Boolean, String) -> Unit) {
        thread {
            try {
                val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText().trim()
                val code = proc.waitFor()
                uiHandler.post { onDone(code == 0, out) }
            } catch (e: Exception) {
                uiHandler.post { onDone(false, e.message ?: "error") }
            }
        }
    }

    private fun showAdbCommandDialog(cmd: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pwr_adb_guide))
            .setMessage("${getString(R.string.pwr_need_root)}\n\nadb shell $cmd")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showPowerToolsMenu() {
        val rooted = isDeviceRooted()
        val statusLine = if (rooted) getString(R.string.pwr_root_yes) else getString(R.string.pwr_root_no)
        val items = arrayOf(
            getString(R.string.pwr_ram),
            getString(R.string.pwr_default_home),
            getString(R.string.pwr_freeze_app),
            getString(R.string.pwr_enable_app),
            getString(R.string.pwr_reboot),
            getString(R.string.pwr_adb_guide)
        )
        AlertDialog.Builder(this)
            .setTitle("${getString(R.string.power_title)}\n$statusLine")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> cleanRamAndShowInfo()
                    1 -> {
                        val cmd = "cmd package set-home-activity $packageName/.MainActivity"
                        if (rooted) {
                            runSuCommand(cmd) { ok, _ ->
                                Toast.makeText(this, if (ok) getString(R.string.pwr_done) else cmd, Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) } catch (_: Exception) {
                                showAdbCommandDialog(cmd)
                            }
                        }
                    }
                    2 -> pickAppToFreeze(rooted, enable = false)
                    3 -> pickAppToFreeze(rooted, enable = true)
                    4 -> {
                        if (rooted) {
                            runSuCommand("reboot") { _, _ -> }
                        } else {
                            showAdbCommandDialog("reboot")
                        }
                    }
                    5 -> {
                        val guide = buildString {
                            append("1) Default Home:\n")
                            append("adb shell cmd package set-home-activity $packageName/.MainActivity\n\n")
                            append("2) Freeze App:\n")
                            append("adb shell pm disable-user --user 0 <package>\n\n")
                            append("3) Restore App:\n")
                            append("adb shell pm enable <package>\n\n")
                            append("4) Faster TV UI (0.5x):\n")
                            append("adb shell settings put global window_animation_scale 0.5\n")
                            append("adb shell settings put global transition_animation_scale 0.5\n")
                            append("adb shell settings put global animator_duration_scale 0.5")
                        }
                        AlertDialog.Builder(this)
                            .setTitle(getString(R.string.pwr_adb_guide))
                            .setMessage(guide)
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun cleanRamAndShowInfo() {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val before = ActivityManager.MemoryInfo()
        am.getMemoryInfo(before)
        for (app in currentApps) {
            try { am.killBackgroundProcesses(app.packageName) } catch (_: Exception) {}
        }
        val after = ActivityManager.MemoryInfo()
        am.getMemoryInfo(after)
        val availMb = after.availMem / (1024 * 1024)
        val totalMb = after.totalMem / (1024 * 1024)
        val freedMb = ((after.availMem - before.availMem).coerceAtLeast(0L)) / (1024 * 1024)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pwr_ram))
            .setMessage("RAM: $availMb MB / $totalMb MB\nFreed: +$freedMb MB")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun pickAppToFreeze(rooted: Boolean, enable: Boolean) {
        if (currentApps.isEmpty()) return
        val names = currentApps.map { it.label }.toTypedArray()
        val title = if (enable) getString(R.string.pwr_enable_app) else getString(R.string.pwr_freeze_app)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(names) { _, which ->
                val pkg = currentApps[which].packageName
                val cmd = if (enable) "pm enable $pkg" else "pm disable-user --user 0 $pkg"
                if (rooted) {
                    runSuCommand(cmd) { ok, out ->
                        Toast.makeText(this, if (ok) getString(R.string.pwr_done) else out, Toast.LENGTH_SHORT).show()
                        loadApps()
                    }
                } else {
                    showAdbCommandDialog(cmd)
                }
            }
            .show()
    }

    private fun showManageAppsDialog() {
        if (currentApps.isEmpty()) return
        val names = currentApps.map { (if (it.isPinned) "★ " else "") + it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.set_manage_apps))
            .setItems(names) { _, which -> showAppOptions(currentApps[which]) }
            .show()
    }

    private fun showReelCountPicker() {
        val labels = arrayOf(getString(R.string.set_reel_auto), "3", "4", "5", "6", "7")
        val vals = intArrayOf(0, 3, 4, 5, 6, 7)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.set_reel_count))
            .setItems(labels) { _, which ->
                prefs.edit().putInt("reel_count_override", vals[which]).apply()
                buildVaultReels(currentApps)
            }
            .show()
    }

    private fun openSystemSettings() {
        try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
    }

    // ─── بناء البكرات المستقلة بدون أي إطارات ───
    private fun computeReelCount(appCount: Int): Int {
        if (appCount <= 0) return 0
        val override = prefs.getInt("reel_count_override", 0)
        if (override in 3..7) return minOf(override, appCount)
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

        val buckets = List(reelCount) { mutableListOf<AppItem>() }
        for ((index, app) in apps.withIndex()) {
            buckets[index % reelCount].add(app)
        }

        for (r in 0 until reelCount) {
            val reelIdx = r
            val rv = VaultReelView(this).apply {
                id = View.generateViewId()
                items = buckets[r]
                updateAccent(activeAccentColor)
                onAppFocused = { item ->
                    lastFocusedReelIndex = reelIdx
                    focusedAppTitle.text = item.label
                }
                onAppLaunch = { item -> launchApp(item) }
                onAppOptions = { item -> showAppOptions(item) }
                onJumpToTopBar = { focusTopBar() }
            }
            reelsContainer.addView(rv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            reelViews.add(rv)
        }

        for (r in reelViews.indices) {
            val rv = reelViews[r]
            rv.nextFocusLeftId = if (r > 0) reelViews[r - 1].id else reelViews.last().id
            rv.nextFocusRightId = if (r < reelViews.lastIndex) reelViews[r + 1].id else reelViews.first().id
            rv.nextFocusUpId = rv.id
            rv.nextFocusDownId = rv.id
        }

        val midIdx = (reelViews.size / 2).coerceIn(0, reelViews.lastIndex)
        lastFocusedReelIndex = midIdx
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
                            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Exception) {
                            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        labels.add(getString(R.string.src_usb))
        actions.add {
            val cands = listOf(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            )
            for (i in cands) { try { startActivity(i); break } catch (_: Exception) {} }
        }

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

    // ─── الترتيب والتثبيت والنقل والحذف ───
    private fun getPinnedSet(): MutableSet<String> =
        prefs.getStringSet("pinned_apps", emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun getCustomOrder(): MutableList<String> {
        val raw = prefs.getString("custom_app_order", "") ?: ""
        return if (raw.isEmpty()) mutableListOf() else raw.split(",").filter { it.isNotEmpty() }.toMutableList()
    }

    private fun saveCustomOrder(order: List<String>) {
        prefs.edit().putString("custom_app_order", order.joinToString(",")).apply()
    }

    private fun moveApp(pkg: String, delta: Int) {
        val order = currentApps.map { it.packageName }.toMutableList()
        val idx = order.indexOf(pkg)
        val newIdx = idx + delta
        if (idx in order.indices && newIdx in order.indices) {
            order.removeAt(idx)
            order.add(newIdx, pkg)
            saveCustomOrder(order)
            loadApps()
        }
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
        val customOrder = getCustomOrder()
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
            } catch (_: Exception) {}
        }

        collect(Intent.CATEGORY_LEANBACK_LAUNCHER, true)
        collect(Intent.CATEGORY_LAUNCHER, false)

        val orderMap = customOrder.withIndex().associate { it.value to it.index }
        val sorted = list.sortedWith(
            compareByDescending<AppItem> { it.isPinned }
                .thenBy { orderMap[it.packageName] ?: Int.MAX_VALUE }
                .thenByDescending { it.isLeanback }
                .thenBy { it.label.lowercase() }
        )
        currentApps = sorted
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
            } catch (_: Exception) {}
        }
    }

    private fun showAppOptions(item: AppItem) {
        val pinLabel = if (item.isPinned) getString(R.string.dialog_unpin) else getString(R.string.dialog_pin)
        val opts = arrayOf(
            getString(R.string.dialog_open),
            pinLabel,
            getString(R.string.dialog_move_up),
            getString(R.string.dialog_move_down),
            getString(R.string.dialog_uninstall),
            getString(R.string.dialog_info)
        )
        AlertDialog.Builder(this)
            .setTitle(item.label)
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> launchApp(item)
                    1 -> togglePin(item.packageName)
                    2 -> moveApp(item.packageName, -1)
                    3 -> moveApp(item.packageName, 1)
                    4 -> try {
                        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${item.packageName}")))
                    } catch (_: Exception) {}
                    5 -> try {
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

    private fun prayerList(): List<Pair<String, String>> = listOf(
        getString(R.string.fajr) to (prefs.getString("pt_fajr", "") ?: ""),
        getString(R.string.dhuhr) to (prefs.getString("pt_dhuhr", "") ?: ""),
        getString(R.string.asr) to (prefs.getString("pt_asr", "") ?: ""),
        getString(R.string.maghrib) to (prefs.getString("pt_maghrib", "") ?: ""),
        getString(R.string.isha) to (prefs.getString("pt_isha", "") ?: "")
    )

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
                adhanPlayer = MediaPlayer().apply {
                    setDataSource(this@MainActivity, Uri.parse(src))
                    setOnPreparedListener { it.start() }
                    setOnCompletionListener { stopAdhan() }
                    setOnErrorListener { _, _, _ -> true }
                    prepareAsync()
                }
            } catch (_: Exception) {}
        } else {
            uiHandler.postDelayed({ adhanBanner.visibility = View.GONE }, 20_000L)
        }
    }

    private fun stopAdhan(hideBanner: Boolean = true) {
        try {
            adhanPlayer?.stop()
            adhanPlayer?.release()
        } catch (_: Exception) {}
        adhanPlayer = null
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
                    3 -> pickDocument("audio/*", REQ_ADHAN_MP3)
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
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}

        when (requestCode) {
            REQ_ADHAN_MP3 -> {
                prefs.edit().putString("custom_adhan_uri", uri.toString()).putBoolean("adhan_enabled", true).apply()
                Toast.makeText(this, getString(R.string.prayer_muezzin), Toast.LENGTH_SHORT).show()
            }
            REQ_BG_IMAGE -> {
                prefs.edit().putString("bg_image_uri", uri.toString()).putString("bg_video_uri", "").apply()
                applySavedBackgroundAndTheme()
            }
            REQ_BG_VIDEO -> {
                prefs.edit().putString("bg_video_uri", uri.toString()).putString("bg_image_uri", "").apply()
                applySavedBackgroundAndTheme()
            }
            REQ_INSTALL_APK -> {
                try {
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(install)
                } catch (_: Exception) {}
            }
        }
    }
}
