package com.aura.tvlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * أسطوانة دوّارة مستقلة بدون أي إطار أو خلفية:
 * - أيقونات دائرية صافية تطفو فوق الخلفية (صورة أو فيديو متحرك).
 * - تلف عمودياً وحدها بأسهم فوق/تحت.
 * - حلقة رفيعة مضيئة حول الأيقونة الوسطى فقط عند تركيز المؤشر عليها.
 */
class VaultReelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var items: List<AppItem> = emptyList()
        set(value) {
            field = value
            circularCache.clear()
            selectedIndex = if (value.isEmpty()) 0 else selectedIndex.coerceIn(0, value.lastIndex)
            scrollOffset = 0f
            invalidate()
        }

    var selectedIndex: Int = 0
        private set

    var onAppFocused: ((AppItem) -> Unit)? = null
    var onAppLaunch: ((AppItem) -> Unit)? = null
    var onAppOptions: ((AppItem) -> Unit)? = null
    var onJumpToTopBar: (() -> Unit)? = null

    private var accentColor: Int = Color.parseColor("#38BDF8")
    private var scrollOffset: Float = 0f
    private var animator: ValueAnimator? = null
    private var focusProgress: Float = 0f
    private var focusAnimator: ValueAnimator? = null

    private val circularCache = HashMap<String, Bitmap>()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rectF = RectF()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        isLongClickable = true
        setBackgroundColor(Color.TRANSPARENT)

        setOnClickListener {
            currentApp()?.let { onAppLaunch?.invoke(it) }
        }
        setOnLongClickListener {
            currentApp()?.let { onAppOptions?.invoke(it) }
            true
        }
        setOnFocusChangeListener { _, hasFocus ->
            animateFocus(if (hasFocus) 1f else 0f)
            if (hasFocus) {
                currentApp()?.let { onAppFocused?.invoke(it) }
            }
        }
    }

    fun updateAccent(accent: Int) {
        accentColor = accent
        invalidate()
    }

    fun currentApp(): AppItem? {
        if (items.isEmpty()) return null
        val idx = ((selectedIndex % items.size) + items.size) % items.size
        return items[idx]
    }

    fun spinBy(delta: Int) {
        if (items.size <= 1) return
        selectedIndex = ((selectedIndex + delta) % items.size + items.size) % items.size
        animator?.cancel()
        animator = ValueAnimator.ofFloat(delta.toFloat(), 0f).apply {
            duration = 185L
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                scrollOffset = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        currentApp()?.let { onAppFocused?.invoke(it) }
    }

    private fun animateFocus(target: Float) {
        focusAnimator?.cancel()
        focusAnimator = ValueAnimator.ofFloat(focusProgress, target).apply {
            duration = 160L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                focusProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                spinBy(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                spinBy(1)
                true
            }
            KeyEvent.KEYCODE_BACK -> {
                onJumpToTopBar?.invoke()
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                event?.startTracking()
                true
            }
            KeyEvent.KEYCODE_MENU -> {
                currentApp()?.let { onAppOptions?.invoke(it) }
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            currentApp()?.let { onAppOptions?.invoke(it) }
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
            && event != null && !event.isCanceled && (event.flags and KeyEvent.FLAG_CANCELED_LONG_PRESS) == 0
        ) {
            currentApp()?.let { onAppLaunch?.invoke(it) }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || items.isEmpty()) return

        val cx = w / 2f
        val cy = h / 2f
        val baseRadius = (minOf(w * 0.34f, h * 0.255f)).coerceAtLeast(24f)
        val drumRadiusY = h * 0.44f
        val stepAngle = Math.toRadians(56.0).toFloat()

        // رسم الأيقونات البعيدة أولاً ثم الأوسط في المقدمة — بدون أي خلفية أو إطار مستطيل
        val slots = listOf(-2, 2, -1, 1, 0)
        for (slot in slots) {
            val pos = slot + scrollOffset
            if (abs(pos) > 2.2f) continue
            if (items.size == 1 && slot != 0) continue
            if (items.size == 2 && abs(slot) >= 2) continue

            val appIdx = ((selectedIndex + slot) % items.size + items.size) % items.size
            val item = items[appIdx]
            val angle = pos * stepAngle
            val cosA = cos(angle.toDouble()).toFloat().coerceAtLeast(0.05f)
            val sinA = sin(angle.toDouble()).toFloat()

            val drawCy = cy + sinA * drumRadiusY
            val scale = 0.56f + 0.44f * cosA
            val focusBoost = if (slot == 0) (1f + 0.13f * focusProgress) else 1f
            val rX = baseRadius * scale * focusBoost
            val rY = rX * (0.45f + 0.55f * cosA)
            val alpha = ((cosA * cosA) * 255f).toInt().coerceIn(28, 255)

            val bmp = getCircularBitmap(item.packageName, item.icon, (baseRadius * 2.5f).toInt().coerceAtLeast(64))
            bitmapPaint.alpha = alpha
            rectF.set(cx - rX, drawCy - rY, cx + rX, drawCy + rY)
            canvas.drawBitmap(bmp, null, rectF, bitmapPaint)

            // هالة دائرية ناعمة فقط حول الأيقونة الوسطى عند تحديد الخانة
            if (abs(pos) < 0.45f && focusProgress > 0.02f) {
                val ringStrength = (1f - abs(pos) / 0.45f) * focusProgress
                glowPaint.color = withAlpha(accentColor, (85 * ringStrength).toInt())
                glowPaint.strokeWidth = 7f
                canvas.drawOval(
                    cx - rX - 3f, drawCy - rY - 3f,
                    cx + rX + 3f, drawCy + rY + 3f,
                    glowPaint
                )

                ringPaint.color = withAlpha(accentColor, (240 * ringStrength).toInt())
                ringPaint.strokeWidth = 2.8f
                canvas.drawOval(
                    cx - rX - 1f, drawCy - rY - 1f,
                    cx + rX + 1f, drawCy + rY + 1f,
                    ringPaint
                )
            }

            if (item.isPinned && abs(pos) < 0.35f) {
                pinPaint.color = withAlpha(accentColor, alpha)
                canvas.drawCircle(cx + rX * 0.72f, drawCy - rY * 0.72f, 5f, pinPaint)
            }
        }
    }

    private fun getCircularBitmap(key: String, drawable: Drawable, size: Int): Bitmap {
        circularCache[key]?.let { return it }
        val src = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val sc = Canvas(src)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(sc)

        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(Matrix())
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.shader = shader
        val r = size / 2f
        c.drawCircle(r, r, r, p)
        src.recycle()
        circularCache[key] = out
        return out
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
