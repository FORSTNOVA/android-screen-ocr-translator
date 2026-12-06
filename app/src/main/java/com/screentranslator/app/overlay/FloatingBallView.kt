package com.screentranslator.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class FloatingBallView(
    context: Context,
    private val windowManager: WindowManager,
    private val layoutParams: WindowManager.LayoutParams,
    private val screenWidthProvider: () -> Int,
    private val screenHeightProvider: () -> Int,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private val ballSizePx = (54 * density).toInt()
    private val tabWidthPx = (20 * density).toInt()
    private val tabHeightPx = (68 * density).toInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val autoCollapseDelayMs = 3000L

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        setShadowLayer(10 * density, 0f, 4 * density, Color.argb(100, 15, 23, 42))
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.argb(230, 255, 255, 255)
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 18f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val tabBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 30, 41, 59)
    }

    private val tabAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3B82F6")
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * density
    }

    private val tabArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val tabPath = Path()
    private val tabRect = RectF()

    var isCollapsed: Boolean = false
        private set

    private var dockOnRight: Boolean = false

    var isTranslating: Boolean = false
        set(value) {
            field = value
            updateGradientShader()
            if (value) {
                cancelAutoCollapse()
                if (isCollapsed) expandFromSideTab()
            } else {
                scheduleAutoCollapse()
            }
            invalidate()
        }

    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isDragging = false
    private var longPressTriggered = false

    private val longPressRunnable = Runnable {
        if (!isDragging && !isCollapsed) {
            longPressTriggered = true
            onLongPress()
        }
    }

    private val autoCollapseRunnable = Runnable {
        if (!isDragging && !isTranslating && !isCollapsed) {
            collapseToSideTab()
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        updateGradientShader()
        scheduleAutoCollapse()
    }

    private fun updateGradientShader() {
        val size = ballSizePx.toFloat()
        val colors = if (isTranslating) {
            intArrayOf(Color.parseColor("#F59E0B"), Color.parseColor("#EA580C"))
        } else {
            intArrayOf(Color.parseColor("#2563EB"), Color.parseColor("#4F46E5"))
        }
        bgPaint.shader = LinearGradient(0f, 0f, size, size, colors, null, Shader.TileMode.CLAMP)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (isCollapsed) {
            setMeasuredDimension(tabWidthPx, tabHeightPx)
        } else {
            setMeasuredDimension(ballSizePx, ballSizePx)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (isCollapsed) {
            drawSideTab(canvas)
        } else {
            drawFloatingBall(canvas)
        }
    }

    private fun drawFloatingBall(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = (minOf(width, height) / 2f) - 4 * density

        canvas.drawCircle(cx, cy, radius, bgPaint)
        canvas.drawCircle(cx, cy, radius, borderPaint)

        val label = if (isTranslating) "…" else "译"
        val fontMetrics = textPaint.fontMetrics
        val baseline = cy - (fontMetrics.ascent + fontMetrics.descent) / 2f
        canvas.drawText(label, cx, baseline, textPaint)
    }

    private fun drawSideTab(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 10f * density
        tabRect.set(0f, 0f, w, h)
        tabPath.reset()
        val radii = if (dockOnRight) {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        } else {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        }
        tabPath.addRoundRect(tabRect, radii, Path.Direction.CW)
        canvas.drawPath(tabPath, tabBgPaint)

        // 侧边亮蓝竖条指示器
        val barX = if (dockOnRight) w - 4f * density else 4f * density
        canvas.drawLine(barX, h * 0.25f, barX, h * 0.75f, tabAccentPaint)

        val arrow = if (dockOnRight) "‹" else "›"
        val textX = if (dockOnRight) w * 0.42f else w * 0.58f
        val fm = tabArrowPaint.fontMetrics
        val baseline = h / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(arrow, textX, baseline, tabArrowPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAutoCollapse()
                initialX = layoutParams.x
                initialY = layoutParams.y
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                isDragging = false
                longPressTriggered = false
                if (!isCollapsed) {
                    postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - initialTouchX).toInt()
                val dy = (event.rawY - initialTouchY).toInt()
                if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    isDragging = true
                    removeCallbacks(longPressRunnable)
                    // 若处于侧边栏收起态且向屏幕内侧滑动，直接展开为悬浮球
                    if (isCollapsed) {
                        val swipedInward = if (dockOnRight) dx < -(16 * density) else dx > (16 * density)
                        if (swipedInward) {
                            expandFromSideTab()
                            initialX = layoutParams.x
                            initialY = layoutParams.y
                            initialTouchX = event.rawX
                            initialTouchY = event.rawY
                            return true
                        }
                    }
                }
                if (isDragging) {
                    val maxH = (screenHeightProvider() - height).coerceAtLeast(0)
                    layoutParams.y = (initialY + dy).coerceIn(0, maxH)
                    if (!isCollapsed) {
                        val maxW = (screenWidthProvider() - width).coerceAtLeast(0)
                        layoutParams.x = (initialX + dx).coerceIn(0, maxW)
                    }
                    runCatching { windowManager.updateViewLayout(this, layoutParams) }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                if (isCollapsed) {
                    if (!isDragging) {
                        expandFromSideTab()
                        scheduleAutoCollapse()
                    }
                    return true
                }

                if (isDragging) {
                    snapOrCollapseToEdge()
                } else if (!longPressTriggered) {
                    onTap()
                }
                scheduleAutoCollapse()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                scheduleAutoCollapse()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun snapOrCollapseToEdge() {
        val screenWidth = screenWidthProvider()
        val margin = (12 * density).toInt()
        val collapseThreshold = (4 * density).toInt()
        val center = layoutParams.x + ballSizePx / 2
        dockOnRight = center >= screenWidth / 2

        val touchedEdge = if (dockOnRight) {
            layoutParams.x >= screenWidth - ballSizePx - collapseThreshold
        } else {
            layoutParams.x <= collapseThreshold
        }

        if (touchedEdge && !isTranslating) {
            collapseToSideTab()
        } else {
            layoutParams.x = if (dockOnRight) {
                (screenWidth - ballSizePx - margin).coerceAtLeast(margin)
            } else {
                margin
            }
            runCatching { windowManager.updateViewLayout(this, layoutParams) }
        }
    }

    fun collapseToSideTab() {
        if (isCollapsed) return
        isCollapsed = true
        val screenWidth = screenWidthProvider()
        val maxY = (screenHeightProvider() - tabHeightPx).coerceAtLeast(0)
        layoutParams.x = if (dockOnRight) {
            (screenWidth - tabWidthPx).coerceAtLeast(0)
        } else {
            0
        }
        layoutParams.y = (layoutParams.y + (ballSizePx - tabHeightPx) / 2).coerceIn(0, maxY)
        requestLayout()
        runCatching { windowManager.updateViewLayout(this, layoutParams) }
        invalidate()
    }

    fun expandFromSideTab() {
        if (!isCollapsed) return
        isCollapsed = false
        val screenWidth = screenWidthProvider()
        val margin = (12 * density).toInt()
        val maxY = (screenHeightProvider() - ballSizePx).coerceAtLeast(0)
        layoutParams.x = if (dockOnRight) {
            (screenWidth - ballSizePx - margin).coerceAtLeast(margin)
        } else {
            margin
        }
        layoutParams.y = (layoutParams.y - (ballSizePx - tabHeightPx) / 2).coerceIn(0, maxY)
        requestLayout()
        runCatching { windowManager.updateViewLayout(this, layoutParams) }
        invalidate()
    }

    fun onScreenSizeChanged() {
        val screenWidth = screenWidthProvider()
        val screenHeight = screenHeightProvider()
        if (isCollapsed) {
            layoutParams.x = if (dockOnRight) (screenWidth - tabWidthPx).coerceAtLeast(0) else 0
            layoutParams.y = layoutParams.y.coerceIn(0, (screenHeight - tabHeightPx).coerceAtLeast(0))
        } else {
            val margin = (12 * density).toInt()
            layoutParams.x = if (dockOnRight) (screenWidth - ballSizePx - margin).coerceAtLeast(margin) else margin
            layoutParams.y = layoutParams.y.coerceIn(0, (screenHeight - ballSizePx).coerceAtLeast(0))
        }
        runCatching { windowManager.updateViewLayout(this, layoutParams) }
    }

    private fun scheduleAutoCollapse() {
        removeCallbacks(autoCollapseRunnable)
        postDelayed(autoCollapseRunnable, autoCollapseDelayMs)
    }

    private fun cancelAutoCollapse() {
        removeCallbacks(autoCollapseRunnable)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressRunnable)
        removeCallbacks(autoCollapseRunnable)
        super.onDetachedFromWindow()
    }
}
