package com.aura.tvlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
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
 * أسطوانة دوّارة مستقلة (مثل خانة قفل الخزنة):
 * - تلف للأعلى والأسفل بشكل مستقل عند الضغط على أسهم الريموت.
 * - تعرض الأيقونات دائرية صافية بدون إطار مربع.
 * - تُحاط الأيقونة الوسطى بهالة مضيئة خفيفة عند تركيز المؤشر عليها.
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

    private var accentColor: Int = Color.parseColor("#38BDF8")
    private var reelFillColor: Int = Color.parseColor("#0B2E52")
    private var scrollOffset: Float = 0f // وحدة واحدة = خانة تطبيق واحدة (يتجه نحو 0 بسلاسة)
    private var animator: ValueAnimator? = null
    private var focusProgress: Float = 0f
    private var focusAnimator: ValueAnimator? = null

    private val circularCache = HashMap<String, Bitmap>()

    private val drumPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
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
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rectF = RectF()
    private var cachedHeight = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        isLongClickable = true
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

    fun updateTheme(accent: Int, fill: Int) {
        accentColor = accent
        reelFillColor = fill
        rebuildShaders(height)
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
        // يبدأ من الإزاحة المعاكسة ويدور بسلاسة إلى الصفر
        val startOffset = delta.toFloat()
        animator = ValueAnimator.ofFloat(startOffset, 0f).apply {
            duration = 190L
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
            duration = 170L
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(h)
    }

    private fun rebuildShaders(h: Int) {
        if (h <= 0) return
        cachedHeight = h
        val darkEdge = blendColor(reelFillColor, Color.BLACK, 0.72f)
        val midTone = blendColor(reelFillColor, Color.WHITE, 0.08f)
        drumPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                withAlpha(darkEdge, 220),
                withAlpha(midTone, 110),
                withAlpha(midTone, 130),
                withAlpha(darkEdge, 225)
            ),
            floatArrayOf(0f, 0.34f, 0.66f, 1f),
            Shader.TileMode.CLAMP
        )

        highlightPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Color.argb(35, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Color.argb(32, 255, 255, 255),
                Color.argb(0, 255, 255, 255)
            ),
            floatArrayOf(0f, 0.14f, 0.50f, 0.85f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (cachedHeight != height) rebuildShaders(height)

        val cx = w / 2f
        val cy = h / 2f

        // جسم الأسطوانة الزجاجية مع تظليل علوي وسفلي يوحي بالالتفاف للخلف
        canvas.drawRect(0f, 0f, w, h, drumPaint)
        canvas.drawRect(0f, 0f, w, h, highlightPaint)

        // إضاءة خلفية ناعمة للخانة المحددة بالريموت
        if (focusProgress > 0.01f) {
            val activeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(accentColor, (34 * focusProgress).toInt())
            }
            canvas.drawRect(0f, 0f, w, h, activeBg)
        }

        if (items.isEmpty()) return

        val baseRadius = (minOf(w * 0.34f, h * 0.255f)).coerceAtLeast(24f)
        val drumRadiusY = h * 0.43f
        val stepAngle = Math.toRadians(54.0).toFloat()

        // ترتيب الرسم: البعيد أولاً ثم الأوسط في المقدمة
        val slots = listOf(-2, 2, -1, 1, 0)
        for (slot in slots) {
            val pos = slot + scrollOffset
            if (abs(pos) > 2.2f) continue

            val appIdx = ((selectedIndex + slot) % items.size + items.size) % items.size
            // لا تكرر نفس الأيقونة فوق وتحت إذا كانت الخانة تحتوي تطبيقاً واحداً فقط
            if (items.size == 1 && slot != 0) continue
            if (items.size == 2 && abs(slot) >= 2) continue

            val item = items[appIdx]
            val angle = pos * stepAngle
            val cosA = cos(angle.toDouble()).toFloat().coerceAtLeast(0.05f)
            val sinA = sin(angle.toDouble()).toFloat()

            val drawCy = cy + sinA * drumRadiusY
            val scale = 0.56f + 0.44f * cosA
            val focusBoost = if (slot == 0) (1f + 0.11f * focusProgress) else 1f
            val rX = baseRadius * scale * focusBoost
            // ضغط عمودي بسيط لمحاكاة التفاف السطح الأسطواني إلى الخلف
            val rY = rX * (0.42f + 0.58f * cosA)
            val alpha = ((cosA * cosA) * 255f).toInt().coerceIn(30, 255)

            val bmp = getCircularBitmap(item.packageName, item.icon, (baseRadius * 2.4f).toInt().coerceAtLeast(64))
            bitmapPaint.alpha = alpha
            rectF.set(cx - rX, drawCy - rY, cx + rX, drawCy + rY)
            canvas.drawBitmap(bmp, null, rectF, bitmapPaint)

            // حلقة مضيئة خفيفة فقط حول الأيقونة الوسطى عند تحديد الخانة بالريموت (بدون إطار مربع)
            if (abs(pos) < 0.45f && focusProgress > 0.02f) {
                val ringStrength = (1f - abs(pos) / 0.45f) * focusProgress
                glowPaint.color = withAlpha(accentColor, (95 * ringStrength).toInt())
                glowPaint.strokeWidth = 7f
                canvas.drawOval(
                    cx - rX - 3f, drawCy - rY - 3f,
                    cx + rX + 3f, drawCy + rY + 3f,
                    glowPaint
                )

                ringPaint.color = withAlpha(accentColor, (245 * ringStrength).toInt())
                ringPaint.strokeWidth = 3f
                canvas.drawOval(
                    cx - rX - 1f, drawCy - rY - 1f,
                    cx + rX + 1f, drawCy + rY + 1f,
                    ringPaint
                )
            }

            // نقطة صغيرة تدل على أن التطبيق مثبّت
            if (item.isPinned && abs(pos) < 0.35f) {
                pinPaint.color = withAlpha(accentColor, alpha)
                canvas.drawCircle(cx + rX * 0.72f, drawCy - rY * 0.72f, 5f, pinPaint)
            }
        }

        // خط علوي وسفلي مضيء خفيف يحدد مسار الخانة النشطة
        if (focusProgress > 0.02f) {
            dividerPaint.color = withAlpha(accentColor, (180 * focusProgress).toInt())
            canvas.drawRect(0f, 0f, w, 3.5f, dividerPaint)
            canvas.drawRect(0f, h - 3.5f, w, h, dividerPaint)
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
        val m = Matrix()
        shader.setLocalMatrix(m)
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

    private fun blendColor(c1: Int, c2: Int, ratio: Float): Int {
        val inv = 1f - ratio
        return Color.rgb(
            (Color.red(c1) * inv + Color.red(c2) * ratio).toInt(),
            (Color.green(c1) * inv + Color.green(c2) * ratio).toInt(),
            (Color.blue(c1) * inv + Color.blue(c2) * ratio).toInt()
        )
    }
}
