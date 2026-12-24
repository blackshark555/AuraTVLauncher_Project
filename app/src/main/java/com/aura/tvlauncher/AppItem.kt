package com.aura.tvlauncher

import android.graphics.drawable.Drawable

data class AppItem(
    val packageName: String,
    val label: String,
    val icon: Drawable,
    val isPinned: Boolean,
    val isLeanback: Boolean
)
