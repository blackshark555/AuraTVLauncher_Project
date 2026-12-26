package com.aura.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.widget.Toast

class AdhanAlarmReceiver : BroadcastReceiver() {

    companion object {
        private var bgPlayer: MediaPlayer? = null
        private val muezzinUrls = listOf(
            "https://www.islamcan.com/audio/adhan/azan1.mp3",
            "https://www.islamcan.com/audio/adhan/azan2.mp3",
            "https://www.islamcan.com/audio/adhan/azan3.mp3",
            ""
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        val prayerName = intent.getStringExtra("prayer_name") ?: ""
        val prayerTime = intent.getStringExtra("prayer_time") ?: ""
        val prefs = context.getSharedPreferences("aura_tv_v2", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("adhan_enabled", true)

        Toast.makeText(
            context,
            "${context.getString(R.string.prayer_time_now)} · $prayerName ($prayerTime)",
            Toast.LENGTH_LONG
        ).show()

        if (!enabled) return
        val mIdx = prefs.getInt("muezzin_idx", 0).coerceIn(0, muezzinUrls.lastIndex)
        val customUri = prefs.getString("custom_adhan_uri", "") ?: ""
        val src = if (customUri.isNotEmpty()) customUri else muezzinUrls[mIdx]
        if (src.isEmpty()) return

        try {
            bgPlayer?.stop()
            bgPlayer?.release()
        } catch (_: Exception) {}
        bgPlayer = null

        try {
            bgPlayer = MediaPlayer().apply {
                setDataSource(context.applicationContext, Uri.parse(src))
                setOnPreparedListener { it.start() }
                setOnCompletionListener {
                    try { it.release() } catch (_: Exception) {}
                    bgPlayer = null
                }
                setOnErrorListener { _, _, _ -> true }
                prepareAsync()
            }
        } catch (_: Exception) {}
    }
}
