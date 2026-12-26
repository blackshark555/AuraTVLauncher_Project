package com.aura.tvlauncher

import android.app.Activity
import android.app.ActivityManager
import android.app.PendingIntent
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import android.view.WindowManager
import android.webkit.WebView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: View
    private lateinit var bgWebView: WebView
    private lateinit var bgVideoView: TextureView
    private lateinit var bgImageView: ImageView
    private lateinit var scrimTop: View
    private lateinit var scrimBottom: View
    private lateinit var reelsContainer: LinearLayout
    private lateinit var focusedAppTitle: TextView
    private lateinit var clockTimeText: TextClock
    private lateinit var clockDateText: TextClock
    private lateinit var nextPrayerText: TextView
    private lateinit var weatherText: TextView
    private lateinit var netStatusIcon: ImageView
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
    private var webViewReady = false
    private var lastAdhanTriggeredKey = ""
    private var lastWeatherFetchMs = 0L

    private var activeAccentColor: Int = Color.parseColor("#38BDF8")
    private var activeTextColor: Int = Color.WHITE

    private data class LiveHtmlTheme(val file: String, val accentHex: String, val textHex: String, val isLight: Boolean)

    private val liveHtmlThemes = listOf(
        LiveHtmlTheme("aurora.html",        "#2DD4BF", "#F8FAFC", false),
        LiveHtmlTheme("rain.html",          "#38BDF8", "#F8FAFC", false),
        LiveHtmlTheme("cosmos.html",        "#A78BFA", "#F8FAFC", false),
        LiveHtmlTheme("sunset.html",        "#FBBF24", "#FFFBEB", false),
        LiveHtmlTheme("minimal_light.html", "#E11D48", "#0F172A", true)
    )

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

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateNextPrayerUIAndCheckAdhan()
            updateNetworkStatusIcon()
            if (System.currentTimeMillis() - lastWeatherFetchMs > 30 * 60_000L) {
                fetchWeatherAsync()
            }
            uiHandler.postDelayed(this, 30_000L)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val sp = newBase.getSharedPreferences("aura_tv_v2", Context.MODE_PRIVATE)
        val lang = sp.getString("app_lang", "") ?: ""
        if (lang.isNotEmpty()) {
            val locale = Locale(lang)
            Locale.setDefault(locale)
            val cfg = Configuration(newBase.resources.configuration)
            cfg.setLocale(locale)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                cfg.setLayoutDirection(locale)
            }
            super.attachBaseContext(newBase.createConfigurationContext(cfg))
        } else {
            super.attachBaseContext(newBase)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        rootLayout = findViewById(R.id.rootLayout)
        bgWebView = findViewById(R.id.bgWebView)
        bgWebView.setBackgroundColor(Color.TRANSPARENT)
        bgWebView.isFocusable = false
        bgWebView.isFocusableInTouchMode = false
        bgWebView.isClickable = false
        bgVideoView = findViewById(R.id.bgVideoView)
        bgImageView = findViewById(R.id.bgImageView)
        scrimTop = findViewById(R.id.scrimTop)
        scrimBottom = findViewById(R.id.scrimBottom)
        reelsContainer = findViewById(R.id.reelsContainer)
        focusedAppTitle = findViewById(R.id.focusedAppTitle)
        clockTimeText = findViewById(R.id.clockTimeText)
        clockDateText = findViewById(R.id.clockDateText)
        nextPrayerText = findViewById(R.id.nextPrayerText)
        weatherText = findViewById(R.id.weatherText)
        netStatusIcon = findViewById(R.id.netStatusIcon)
        hintText = findViewById(R.id.hintText)
        adhanBanner = findViewById(R.id.adhanBanner)

        val btnSettings = findViewById<Button>(R.id.btnSettings)
        val btnPrayer = findViewById<Button>(R.id.btnPrayer)
        val btnSources = findViewById<Button>(R.id.btnSources)
        // الترتيب المطلوب: الإعدادات · الأذان · المصادر
        topButtons = listOf(btnSettings, btnPrayer, btnSources)

        btnSettings.setOnClickListener { showAuraSettingsMenu() }
        btnPrayer.setOnClickListener { showPrayerDialog() }
        btnSources.setOnClickListener { showSourcesDialog() }
        adhanBanner.setOnClickListener { stopAdhan() }

        wireTopButtons()
        setupVideoTextureListener()
        applySavedBackgroundAndTheme()
        loadApps()
        showCachedWeather()
        updateNetworkStatusIcon()
        updateNextPrayerUIAndCheckAdhan()
        scheduleNextAdhanAlarm()
        uiHandler.postDelayed({
            if (!isFinishing) {
                fetchPrayerTimesAsync()
                fetchWeatherAsync()
            }
        }, 5_000L)
        uiHandler.postDelayed(tickRunnable, 30_000L)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    // ─── نافذة زجاجية أنيقة موحّدة (بدل الصندوق الرمادي الكئيب) ───
    private fun showGlassListDialog(
        title: String,
        items: Array<String>,
        subtitle: String? = null,
        onBack: (() -> Unit)? = null,
        onSelect: (Int) -> Unit
    ) {
        val view = layoutInflater.inflate(R.layout.dialog_glass_list, null)
        view.findViewById<TextView>(R.id.dlgTitle).text = title
        val sub = view.findViewById<TextView>(R.id.dlgSubtitle)
        if (!subtitle.isNullOrBlank()) {
            sub.text = subtitle
            sub.visibility = View.VISIBLE
        }
        val listView = view.findViewById<ListView>(R.id.dlgList)
        listView.adapter = ArrayAdapter(this, R.layout.dialog_glass_item, items)

        var selected = false
        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        listView.setOnItemClickListener { _, _, position, _ ->
            selected = true
            dialog.dismiss()
            onSelect(position)
        }
        dialog.setOnCancelListener {
            if (!selected) onBack?.invoke()
        }
        dialog.show()
        listView.post { listView.requestFocus() }
    }

    private fun showGlassMessage(title: String, message: String, onBack: (() -> Unit)? = null) {
        showGlassListDialog(title, arrayOf(getString(R.string.dialog_ok)), subtitle = message, onBack = onBack) {
            onBack?.invoke()
        }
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
                val localVid = File(filesDir, "custom_bg.mp4")
                val vUri = prefs.getString("bg_video_uri", "") ?: ""
                if (prefs.getBoolean("use_local_vid", false) && localVid.exists()) {
                    startBackgroundVideo(Uri.fromFile(localVid))
                } else if (vUri.isNotEmpty()) {
                    startBackgroundVideo(Uri.parse(vUri))
                }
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
        updateNetworkStatusIcon()
        val htmlThemeFile = prefs.getString("bg_html_theme", "aurora.html") ?: "aurora.html"
        val videoUri = prefs.getString("bg_video_uri", "") ?: ""
        val useLocalVid = prefs.getBoolean("use_local_vid", false)
        val imageUri = prefs.getString("bg_image_uri", "") ?: ""
        val useLocalBg = prefs.getBoolean("use_local_bg", false)

        if (htmlThemeFile.isNotEmpty()) {
            try { bgWebView.onResume() } catch (_: Exception) {}
            if (bgWebView.visibility != View.VISIBLE) applySavedBackgroundAndTheme()
        } else if (useLocalVid || videoUri.isNotEmpty()) {
            val playing = try { bgVideoPlayer?.isPlaying == true } catch (_: Exception) { false }
            if (playing) {
                try { bgVideoPlayer?.start() } catch (_: Exception) {}
            } else {
                applySavedBackgroundAndTheme()
            }
        } else if (useLocalBg || imageUri.isNotEmpty()) {
            if (bgImageView.drawable == null || bgImageView.visibility != View.VISIBLE) {
                applySavedBackgroundAndTheme()
            }
        }
    }

    private fun updateNetworkStatusIcon() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork
                val caps = cm.getNetworkCapabilities(net)
                when {
                    caps == null -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_offline)
                        netStatusIcon.alpha = 0.5f
                    }
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_ethernet)
                        netStatusIcon.alpha = 1f
                    }
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_wifi)
                        netStatusIcon.alpha = 1f
                    }
                    else -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_offline)
                        netStatusIcon.alpha = 0.6f
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val info = cm.activeNetworkInfo
                when {
                    info == null || !info.isConnected -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_offline)
                        netStatusIcon.alpha = 0.5f
                    }
                    info.type == ConnectivityManager.TYPE_ETHERNET -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_ethernet)
                        netStatusIcon.alpha = 1f
                    }
                    info.type == ConnectivityManager.TYPE_WIFI -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_wifi)
                        netStatusIcon.alpha = 1f
                    }
                    else -> {
                        netStatusIcon.setImageResource(R.drawable.ic_net_offline)
                        netStatusIcon.alpha = 0.6f
                    }
                }
            }
        } catch (_: Exception) {
            netStatusIcon.setImageResource(R.drawable.ic_net_offline)
            netStatusIcon.alpha = 0.5f
        }
    }

    override fun onPause() {
        super.onPause()
        try { bgVideoPlayer?.pause() } catch (_: Exception) {}
        try { bgWebView.onPause() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacks(tickRunnable)
        stopAdhan()
        stopBackgroundVideo()
        try { bgWebView.destroy() } catch (_: Exception) {}
        try { unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (adhanBanner.visibility == View.VISIBLE) {
            stopAdhan()
            return
        }
        val inTopBar = topButtons.any { it.hasFocus() }
        if (inTopBar) focusReels() else focusTopBar()
    }

    // ─── الخلفية وتكييف الألوان والظل ───
    private fun applySavedBackgroundAndTheme() {
        val htmlThemeFile = prefs.getString("bg_html_theme", "aurora.html") ?: "aurora.html"
        val videoUri = prefs.getString("bg_video_uri", "") ?: ""
        val imageUri = prefs.getString("bg_image_uri", "") ?: ""

        if (htmlThemeFile.isNotEmpty()) {
            stopBackgroundVideo()
            bgVideoView.visibility = View.GONE
            bgImageView.visibility = View.GONE
            val match = liveHtmlThemes.firstOrNull { it.file == htmlThemeFile } ?: liveHtmlThemes.first()
            if (!webViewReady) {
                bgWebView.settings.javaScriptEnabled = true
                webViewReady = true
            }
            bgWebView.visibility = View.VISIBLE
            bgWebView.loadUrl("file:///android_asset/themes/${match.file}")
            applyColors(Color.parseColor(match.accentHex), Color.parseColor(match.textHex), isLightBg = match.isLight)
            return
        }

        bgWebView.visibility = View.GONE

        val localVidFile = File(filesDir, "custom_bg.mp4")
        val useLocalVid = prefs.getBoolean("use_local_vid", false) && localVidFile.exists()
        if (useLocalVid || videoUri.isNotEmpty()) {
            val playUri = if (useLocalVid) Uri.fromFile(localVidFile) else Uri.parse(videoUri)
            bgImageView.visibility = View.GONE
            bgVideoView.visibility = View.VISIBLE
            if (bgSurface != null) startBackgroundVideo(playUri)
            extractAdaptiveColorsFromVideo(playUri)
            return
        }

        stopBackgroundVideo()
        bgVideoView.visibility = View.GONE

        val localBgFile = File(filesDir, "custom_bg.jpg")
        if (imageUri.isNotEmpty() || localBgFile.exists()) {
            if (imageUri.isNotEmpty() || prefs.getBoolean("use_local_bg", false)) {
                loadImageWallpaperSafely(imageUri, localBgFile)
                return
            }
        }

        bgImageView.visibility = View.GONE
        val idx = prefs.getInt("theme_idx", 0).coerceIn(0, themes.lastIndex)
        val th = themes[idx]
        rootLayout.setBackgroundResource(th.drawable)
        applyColors(Color.parseColor(th.accentHex), Color.parseColor(th.textHex), isLightBg = false)
    }

    private fun decodeSampledBitmap(source: () -> java.io.InputStream?, maxW: Int, maxH: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            source()?.use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            var sample = 1
            while (opts.outWidth / sample > maxW || opts.outHeight / sample > maxH) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            source()?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadImageWallpaperSafely(imageUri: String, localBgFile: File) {
        val dm = resources.displayMetrics
        val maxW = dm.widthPixels.coerceIn(640, 1920)
        val maxH = dm.heightPixels.coerceIn(360, 1080)
        thread {
            val bmp: Bitmap? = if (localBgFile.exists()) {
                decodeSampledBitmap({ localBgFile.inputStream() }, maxW, maxH)
            } else if (imageUri.isNotEmpty()) {
                val uri = Uri.parse(imageUri)
                decodeSampledBitmap({ contentResolver.openInputStream(uri) }, maxW, maxH)
            } else {
                null
            }
            uiHandler.post {
                if (bmp != null && !isFinishing) {
                    bgImageView.setImageBitmap(bmp)
                    bgImageView.visibility = View.VISIBLE
                    applyAdaptiveColorsFromBitmap(bmp)
                } else {
                    bgImageView.visibility = View.GONE
                    val idx = prefs.getInt("theme_idx", 0).coerceIn(0, themes.lastIndex)
                    val th = themes[idx]
                    rootLayout.setBackgroundResource(th.drawable)
                    applyColors(Color.parseColor(th.accentHex), Color.parseColor(th.textHex), isLightBg = false)
                }
            }
        }
    }

    private fun startBackgroundVideo(uri: Uri) {
        val s = bgSurface ?: return
        stopBackgroundVideo()
        try {
            bgVideoPlayer = MediaPlayer().apply {
                setSurface(s)
                setDataSource(this@MainActivity, uri)
                isLooping = true
                val vol = if (prefs.getBoolean("bg_sound_enabled", false)) 1f else 0f
                setVolume(vol, vol)
                setOnPreparedListener { it.start() }
                setOnErrorListener { _, _, _ -> true }
                prepareAsync()
            }
        } catch (_: Exception) {}
    }

    private fun stopBackgroundVideo() {
        try {
            bgVideoPlayer?.stop()
            bgVideoPlayer?.release()
        } catch (_: Exception) {}
        bgVideoPlayer = null
    }

    private fun extractAdaptiveColorsFromVideo(uri: Uri) {
        thread {
            try {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(this, uri)
                val frame = mmr.getFrameAtTime(1_000_000)
                mmr.release()
                if (frame != null) uiHandler.post { applyAdaptiveColorsFromBitmap(frame) }
            } catch (_: Exception) {}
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
        applyColors(Color.HSVToColor(hsv), if (isLight) Color.parseColor("#0F172A") else Color.WHITE, isLightBg = isLight)
    }

    private fun applyColors(accent: Int, textColor: Int, isLightBg: Boolean) {
        activeAccentColor = accent
        activeTextColor = textColor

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
        weatherText.setTextColor(textColor)
        netStatusIcon.setColorFilter(textColor)
        weatherText.setShadowLayer(shadowRadius, 0f, 1f, shadowColor)
        focusedAppTitle.setTextColor(textColor)
        focusedAppTitle.setShadowLayer(shadowRadius, 0f, 1.5f, shadowColor)
        hintText.setTextColor(Color.argb(230, Color.red(textColor), Color.green(textColor), Color.blue(textColor)))
        hintText.setShadowLayer(6f, 0f, 1.5f, shadowColor)

        for (btn in topButtons) {
            btn.setTextColor(if (btn.hasFocus()) accent else textColor)
            btn.setShadowLayer(shadowRadius, 0f, 1f, shadowColor)
        }
        for (rv in reelViews) {
            rv.updateAccent(accent)
        }
    }

    // ─── الخلفيات (1: خلفيات شاشة · 2: خلفيات متحركة · 3: الثيمات) ───
    private fun showWallpaperAndThemeMenu(fromSettings: Boolean = false) {
        val soundOn = prefs.getBoolean("bg_sound_enabled", false)
        val options = arrayOf(
            getString(R.string.wp_pick_image),
            getString(R.string.wp_pick_video),
            if (soundOn) getString(R.string.wp_sound_on) else getString(R.string.wp_sound_off),
            getString(R.string.wp_live_aurora),
            getString(R.string.wp_live_rain),
            getString(R.string.wp_live_cosmos),
            getString(R.string.wp_live_sunset),
            getString(R.string.wp_live_light),
            getString(R.string.theme_ocean),
            getString(R.string.theme_obsidian),
            getString(R.string.theme_emerald),
            getString(R.string.theme_crimson),
            getString(R.string.theme_gold)
        )
        showGlassListDialog(getString(R.string.wallpaper_title), options, onBack = { if (fromSettings) showAuraSettingsMenu() }) { which ->
            when (which) {
                0 -> pickDocument("image/*", REQ_BG_IMAGE)
                1 -> pickDocument("video/*", REQ_BG_VIDEO)
                2 -> {
                    val next = !soundOn
                    prefs.edit().putBoolean("bg_sound_enabled", next).apply()
                    val v = if (next) 1f else 0f
                    try { bgVideoPlayer?.setVolume(v, v) } catch (_: Exception) {}
                    showWallpaperAndThemeMenu(fromSettings)
                }
                in 3..7 -> {
                    prefs.edit()
                        .putString("bg_html_theme", liveHtmlThemes[which - 3].file)
                        .putBoolean("use_local_bg", false)
                        .putBoolean("use_local_vid", false)
                        .putString("bg_image_uri", "")
                        .putString("bg_video_uri", "")
                        .apply()
                    applySavedBackgroundAndTheme()
                }
                in 8..12 -> {
                    prefs.edit()
                        .putInt("theme_idx", which - 8)
                        .putString("bg_html_theme", "")
                        .putBoolean("use_local_bg", false)
                        .putBoolean("use_local_vid", false)
                        .putString("bg_image_uri", "")
                        .putString("bg_video_uri", "")
                        .apply()
                    applySavedBackgroundAndTheme()
                }
            }
        }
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

    // ─── إعدادات (مبسّطة ونظيفة تماماً حسب الطلب) ───
    private fun showAuraSettingsMenu() {
        val items = arrayOf(
            getString(R.string.set_manage_apps),
            getString(R.string.set_install_apk),
            getString(R.string.set_prayer),
            getString(R.string.set_wallpaper),
            getString(R.string.set_language),
            getString(R.string.set_power_tools),
            getString(R.string.set_about)
        )
        showGlassListDialog(getString(R.string.settings_title), items) { which ->
            when (which) {
                0 -> showManageAppsDialog(fromSettings = true)
                1 -> pickDocument("application/vnd.android.package-archive", REQ_INSTALL_APK)
                2 -> showPrayerDialog(fromSettings = true)
                3 -> showWallpaperAndThemeMenu(fromSettings = true)
                4 -> showLanguagePicker()
                5 -> showAdvancedToolsMenu()
                6 -> showAboutDialog()
            }
        }
    }

    private fun showLanguagePicker() {
        val labels = arrayOf(
            getString(R.string.lang_system),
            getString(R.string.lang_ar),
            getString(R.string.lang_fr),
            getString(R.string.lang_en)
        )
        val codes = arrayOf("", "ar", "fr", "en")
        showGlassListDialog(getString(R.string.lang_title), labels, onBack = { showAuraSettingsMenu() }) { which ->
            prefs.edit().putString("app_lang", codes[which]).apply()
            recreate()
        }
    }

    private fun showAboutDialog() {
        val repoUrl = "https://github.com/blackshark555/AuraTVLauncher_Project"
        val subtitle = "Aura TV Launcher v2.4.0\n${getString(R.string.about_dev)}\n$repoUrl"
        val options = arrayOf(
            getString(R.string.about_github),
            getString(R.string.dialog_ok)
        )
        showGlassListDialog(getString(R.string.about_title), options, subtitle = subtitle, onBack = { showAuraSettingsMenu() }) { which ->
            if (which == 0) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    Toast.makeText(this, repoUrl, Toast.LENGTH_LONG).show()
                }
            } else {
                showAuraSettingsMenu()
            }
        }
    }

    // ─── أدوات متقدمة: فقط خياران آمنان (تعيين كواجهة افتراضية + حالة الذاكرة) ───
    private fun showAdvancedToolsMenu() {
        val items = arrayOf(
            getString(R.string.pwr_default_home),
            getString(R.string.pwr_ram),
            getString(R.string.pwr_reel_count),
            getString(R.string.pwr_sort_mode),
            getString(R.string.set_system_settings)
        )
        showGlassListDialog(getString(R.string.power_title), items, onBack = { showAuraSettingsMenu() }) { which ->
            when (which) {
                0 -> {
                    try {
                        startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                    } catch (_: Exception) {
                        try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
                    }
                }
                1 -> showRamInfo()
                2 -> showReelCountPicker()
                3 -> showSortModePicker()
                4 -> {
                    try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
                }
            }
        }
    }

    private fun showReelCountPicker() {
        val labels = arrayOf(getString(R.string.reel_auto), "3", "4", "5", "6", "7")
        val vals = intArrayOf(0, 3, 4, 5, 6, 7)
        showGlassListDialog(getString(R.string.pwr_reel_count), labels, onBack = { showAdvancedToolsMenu() }) { which ->
            prefs.edit().putInt("reel_count_override", vals[which]).apply()
            buildVaultReels(currentApps)
            showAdvancedToolsMenu()
        }
    }

    private fun showSortModePicker() {
        val labels = arrayOf(
            getString(R.string.sort_alpha),
            getString(R.string.sort_most_used),
            getString(R.string.sort_grouped)
        )
        val modes = arrayOf("alpha", "most_used", "grouped")
        showGlassListDialog(getString(R.string.pwr_sort_mode), labels, onBack = { showAdvancedToolsMenu() }) { which ->
            prefs.edit().putString("app_sort_mode", modes[which]).apply()
            loadApps()
            showAdvancedToolsMenu()
        }
    }

    private fun showRamInfo() {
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
        showGlassMessage(getString(R.string.pwr_ram), "${getString(R.string.ram_available)}: $availMb MB / $totalMb MB\n${getString(R.string.ram_freed)}: +$freedMb MB", onBack = { showAdvancedToolsMenu() })
    }

    private fun showManageAppsDialog(fromSettings: Boolean = false) {
        if (currentApps.isEmpty()) return
        val names = currentApps.map { (if (it.isPinned) "★ " else "") + it.label }.toTypedArray()
        showGlassListDialog(
            getString(R.string.set_manage_apps),
            names,
            onBack = { if (fromSettings) showAuraSettingsMenu() }
        ) { which ->
            showAppOptions(currentApps[which], fromManageApps = true)
        }
    }

    // ─── البكرات المستقلة ───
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

    private fun appCategoryBucket(item: AppItem): Int {
        val s = "${item.packageName} ${item.label}".lowercase()
        return when {
            listOf("youtube", "netflix", "disney", "prime", "shahid", "osn", "tv", "iptv", "plex", "kodi", "video", "vlc", "media", "mxplayer").any { s.contains(it) } -> 0
            listOf("music", "spotify", "audio", "radio", "sound", "deezer", "anghami").any { s.contains(it) } -> 1
            listOf("game", "play", "retro", "psp", "emulator", "arcade").any { s.contains(it) } -> 2
            listOf("browser", "chrome", "firefox", "download", "file", "manager", "explorer", "cast", "mirror", "keyboard", "settings", "store").any { s.contains(it) } -> 3
            else -> 4
        }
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

    // ─── المصادر ───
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

        showGlassListDialog(getString(R.string.sources_title), labels.toTypedArray()) { which ->
            actions[which]()
        }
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
        thread {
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

            val mode = prefs.getString("app_sort_mode", "alpha") ?: "alpha"
            val orderMap = customOrder.withIndex().associate { it.value to it.index }
            val sorted = when (mode) {
                "most_used" -> list.sortedWith(
                    compareByDescending<AppItem> { it.isPinned }
                        .thenByDescending { prefs.getInt("usage_${it.packageName}", 0) }
                        .thenBy { it.label.lowercase() }
                )
                "grouped" -> list.sortedWith(
                    compareByDescending<AppItem> { it.isPinned }
                        .thenBy { appCategoryBucket(it) }
                        .thenBy { it.label.lowercase() }
                )
                else -> list.sortedWith(
                    compareByDescending<AppItem> { it.isPinned }
                        .thenBy { orderMap[it.packageName] ?: Int.MAX_VALUE }
                        .thenBy { it.label.lowercase() }
                )
            }
            uiHandler.post {
                if (!isFinishing) {
                    currentApps = sorted
                    buildVaultReels(sorted)
                }
            }
        }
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
                val k = "usage_${item.packageName}"
                prefs.edit().putInt(k, prefs.getInt(k, 0) + 1).apply()
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {}
        }
    }

    private fun showAppOptions(item: AppItem, fromManageApps: Boolean = false) {
        val pinLabel = if (item.isPinned) getString(R.string.dialog_unpin) else getString(R.string.dialog_pin)
        val opts = arrayOf(
            getString(R.string.dialog_open),
            pinLabel,
            getString(R.string.dialog_move_up),
            getString(R.string.dialog_move_down),
            getString(R.string.dialog_uninstall),
            getString(R.string.dialog_info)
        )
        showGlassListDialog(item.label, opts, onBack = { if (fromManageApps) showManageAppsDialog(fromSettings = true) }) { w ->
            when (w) {
                0 -> launchApp(item)
                1 -> togglePin(item.packageName)
                2 -> moveApp(item.packageName, -1)
                3 -> moveApp(item.packageName, 1)
                4 -> try { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${item.packageName}"))) } catch (_: Exception) {}
                5 -> try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${item.packageName}")
                    })
                } catch (_: Exception) {}
            }
        }
    }

    // ─── الطقس ودرجة الحرارة (Open-Meteo مجاني لكل مدن العالم بدون مفتاح) ───
    private fun showCachedWeather() {
        val cached = prefs.getString("weather_display", "") ?: ""
        weatherText.text = cached
    }

    private fun wmoToArabic(code: Int): String = when (code) {
        0 -> getString(R.string.wx_clear)
        1, 2 -> getString(R.string.wx_partly)
        3 -> getString(R.string.wx_cloudy)
        45, 48 -> getString(R.string.wx_fog)
        51, 53, 55, 61, 63, 65, 80, 81, 82 -> getString(R.string.wx_rain)
        71, 73, 75, 77, 85, 86 -> getString(R.string.wx_snow)
        95, 96, 99 -> getString(R.string.wx_storm)
        else -> getString(R.string.wx_mild)
    }

    private fun fetchWeatherAsync() {
        val city = prefs.getString("prayer_city", "Algiers") ?: "Algiers"
        lastWeatherFetchMs = System.currentTimeMillis()
        thread {
            try {
                val q = URLEncoder.encode(city, "UTF-8")
                val geoUrl = URL("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&format=json")
                val geoConn = (geoUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 8000
                }
                val geoBody = geoConn.inputStream.bufferedReader().readText()
                geoConn.disconnect()
                val results = JSONObject(geoBody).optJSONArray("results") ?: return@thread
                if (results.length() == 0) return@thread
                val first = results.getJSONObject(0)
                val lat = first.getDouble("latitude")
                val lon = first.getDouble("longitude")

                val wxUrl = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code")
                val wxConn = (wxUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 8000
                }
                val wxBody = wxConn.inputStream.bufferedReader().readText()
                wxConn.disconnect()
                val cur = JSONObject(wxBody).getJSONObject("current")
                val temp = cur.getDouble("temperature_2m").roundToInt()
                val code = cur.getInt("weather_code")
                val display = "${wmoToArabic(code)}  $temp°"
                prefs.edit().putString("weather_display", display).apply()
                uiHandler.post { weatherText.text = display }
            } catch (_: Exception) {
                uiHandler.post { showCachedWeather() }
            }
        }
    }

    // ─── مواقيت الصلاة لكل دول العالم + اختيار المؤذن والأذان ───
    private fun fetchPrayerTimesAsync() {
        val city = prefs.getString("prayer_city", "Algiers") ?: "Algiers"
        val country = prefs.getString("prayer_country", "Algeria") ?: "Algeria"
        thread {
            try {
                val c = URLEncoder.encode(city, "UTF-8")
                val co = URLEncoder.encode(country, "UTF-8")
                val url = URL("https://api.aladhan.com/v1/timingsByCity?city=$c&country=$co&method=3")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 8000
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
                uiHandler.post { updateNextPrayerUIAndCheckAdhan(); scheduleNextAdhanAlarm() }
            } catch (_: Exception) {
                uiHandler.post { updateNextPrayerUIAndCheckAdhan(); scheduleNextAdhanAlarm() }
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
            nextPrayerText.text = prefs.getString("prayer_city", "") ?: ""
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

    private fun scheduleNextAdhanAlarm() {
        val list = prayerList().filter { it.second.contains(":") }
        if (list.isEmpty()) return
        val nowCal = Calendar.getInstance()
        val nowHm = SimpleDateFormat("HH:mm", Locale.US).format(nowCal.time)
        val next = list.firstOrNull { it.second > nowHm } ?: list.first()
        val parts = next.second.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return

        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h)
            set(Calendar.MINUTE, m)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= nowCal.timeInMillis) add(Calendar.DAY_OF_YEAR, 1)
        }

        val intent = Intent(this, AdhanAlarmReceiver::class.java).apply {
            putExtra("prayer_name", next.first)
            putExtra("prayer_time", next.second)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pi = PendingIntent.getBroadcast(this, 909, intent, flags)
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
            } else {
                am.set(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
            }
        } catch (_: Exception) {}
    }

    private fun triggerAdhan(prayerName: String, timeStr: String) {
        adhanBanner.text = "${getString(R.string.prayer_time_now)} · $prayerName ($timeStr)"
        adhanBanner.visibility = View.VISIBLE

        val enabled = prefs.getBoolean("adhan_enabled", true)
        val mIdx = prefs.getInt("muezzin_idx", 0).coerceIn(0, muezzinUrls.lastIndex)
        val customUri = prefs.getString("custom_adhan_uri", "") ?: ""
        val src = if (customUri.isNotEmpty()) customUri else muezzinUrls[mIdx]

        try { bgVideoPlayer?.setVolume(0f, 0f) } catch (_: Exception) {}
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
        if (hideBanner) {
            adhanBanner.visibility = View.GONE
            val v = if (prefs.getBoolean("bg_sound_enabled", false)) 1f else 0f
            try { bgVideoPlayer?.setVolume(v, v) } catch (_: Exception) {}
        }
    }

    private fun showPrayerDialog(fromSettings: Boolean = false) {
        val city = prefs.getString("prayer_city", "Algiers") ?: "Algiers"
        val country = prefs.getString("prayer_country", "Algeria") ?: "Algeria"
        val times = prayerList().joinToString("   |   ") { "${it.first} ${if (it.second.isEmpty()) "--:--" else it.second}" }
        val adhanOn = prefs.getBoolean("adhan_enabled", true)
        val wx = prefs.getString("weather_display", "") ?: ""
        val sub = if (wx.isNotEmpty()) "$city, $country  •  $wx\n$times" else "$city, $country\n$times"

        val options = arrayOf(
            getString(R.string.prayer_location),
            getString(R.string.prayer_muezzin),
            if (adhanOn) getString(R.string.prayer_adhan_on) else getString(R.string.prayer_adhan_off),
            getString(R.string.prayer_custom_mp3)
        )
        showGlassListDialog(getString(R.string.prayer_title), options, subtitle = sub, onBack = { if (fromSettings) showAuraSettingsMenu() }) { which ->
            when (which) {
                0 -> showLocationInputDialog(fromSettings)
                1 -> showMuezzinPicker(fromSettings)
                2 -> {
                    prefs.edit().putBoolean("adhan_enabled", !adhanOn).apply()
                    showPrayerDialog(fromSettings)
                }
                3 -> pickDocument("audio/*", REQ_ADHAN_MP3)
            }
        }
    }

    private fun showLocationInputDialog(fromSettings: Boolean = false) {
        val presets = arrayOf(
            "Djemorah, Algeria",
            "Biskra, Algeria",
            "Algiers, Algeria",
            "Oran, Algeria",
            "Constantine, Algeria",
            "Casablanca, Morocco",
            "Rabat, Morocco",
            "Tunis, Tunisia",
            "Tripoli, Libya",
            "Cairo, Egypt",
            "Makkah, Saudi Arabia",
            "Madinah, Saudi Arabia",
            "Riyadh, Saudi Arabia",
            "Dubai, UAE",
            "Doha, Qatar",
            "Kuwait City, Kuwait",
            "Amman, Jordan",
            "Jerusalem, Palestine",
            "Baghdad, Iraq",
            "Istanbul, Turkey",
            "Paris, France",
            "Madrid, Spain",
            "Berlin, Germany",
            "London, UK",
            "New York, USA",
            "Toronto, Canada",
            "Kuala Lumpur, Malaysia",
            "Jakarta, Indonesia",
            getString(R.string.prayer_custom_city)
        )
        showGlassListDialog(getString(R.string.prayer_location), presets, onBack = { showPrayerDialog(fromSettings) }) { which ->
            if (which == presets.lastIndex) {
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(40, 20, 40, 8)
                }
                val etCity = EditText(this).apply { hint = getString(R.string.hint_city) }
                val etCountry = EditText(this).apply { hint = getString(R.string.hint_country) }
                box.addView(etCity)
                box.addView(etCountry)
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.prayer_location))
                    .setView(box)
                    .setPositiveButton(getString(R.string.dialog_ok)) { _, _ ->
                        val c = etCity.text.toString().trim().ifEmpty { "Algiers" }
                        val co = etCountry.text.toString().trim().ifEmpty { "Algeria" }
                        prefs.edit().putString("prayer_city", c).putString("prayer_country", co).apply()
                        nextPrayerText.text = getString(R.string.prayer_loading)
                        fetchPrayerTimesAsync()
                        fetchWeatherAsync()
                    }
                    .show()
            } else {
                val parts = presets[which].split(",").map { it.trim() }
                prefs.edit().putString("prayer_city", parts[0]).putString("prayer_country", parts[1]).apply()
                nextPrayerText.text = getString(R.string.prayer_loading)
                fetchPrayerTimesAsync()
                fetchWeatherAsync()
            }
        }
    }

    private fun showMuezzinPicker(fromSettings: Boolean = false) {
        val names = arrayOf(
            getString(R.string.muezzin_makkah),
            getString(R.string.muezzin_madinah),
            getString(R.string.muezzin_quds),
            getString(R.string.muezzin_silent)
        )
        showGlassListDialog(getString(R.string.prayer_muezzin), names, onBack = { showPrayerDialog(fromSettings) }) { which ->
            prefs.edit().putInt("muezzin_idx", which).putString("custom_adhan_uri", "").apply()
            Toast.makeText(this, names[which], Toast.LENGTH_SHORT).show()
        }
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
                val dm = resources.displayMetrics
                val maxW = dm.widthPixels.coerceIn(640, 1920)
                val maxH = dm.heightPixels.coerceIn(360, 1080)
                thread {
                    val bmp = decodeSampledBitmap({ contentResolver.openInputStream(uri) }, maxW, maxH)
                    if (bmp != null) {
                        try {
                            val outFile = File(filesDir, "custom_bg.jpg")
                            FileOutputStream(outFile).use { fos ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos)
                            }
                            prefs.edit()
                                .putBoolean("use_local_bg", true)
                                .putString("bg_image_uri", uri.toString())
                                .putString("bg_video_uri", "")
                                .putString("bg_html_theme", "")
                                .apply()
                        } catch (_: Throwable) {}
                        uiHandler.post {
                            if (!isFinishing) {
                                stopBackgroundVideo()
                                bgVideoView.visibility = View.GONE
                                bgWebView.visibility = View.GONE
                                bgImageView.setImageBitmap(bmp)
                                bgImageView.visibility = View.VISIBLE
                                applyAdaptiveColorsFromBitmap(bmp)
                            }
                        }
                    } else {
                        uiHandler.post {
                            Toast.makeText(this, getString(R.string.src_none), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            REQ_BG_VIDEO -> {
                thread {
                    var savedLocal = false
                    try {
                        val outFile = File(filesDir, "custom_bg.mp4")
                        val maxBytes = 120L * 1024L * 1024L
                        var copied = 0L
                        contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(outFile).use { output ->
                                val buf = ByteArray(64 * 1024)
                                var read = input.read(buf)
                                while (read != -1 && copied + read <= maxBytes) {
                                    output.write(buf, 0, read)
                                    copied += read
                                    read = input.read(buf)
                                }
                                if (read == -1 && copied > 0) savedLocal = true
                            }
                        }
                        if (!savedLocal) outFile.delete()
                    } catch (_: Throwable) {
                        savedLocal = false
                    }
                    prefs.edit()
                        .putBoolean("use_local_vid", savedLocal)
                        .putBoolean("use_local_bg", false)
                        .putString("bg_video_uri", uri.toString())
                        .putString("bg_image_uri", "")
                        .putString("bg_html_theme", "")
                        .apply()
                    uiHandler.post {
                        if (!isFinishing) applySavedBackgroundAndTheme()
                    }
                }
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
