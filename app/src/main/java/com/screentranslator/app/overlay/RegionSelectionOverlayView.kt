package com.screentranslator.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class RegionSelectionOverlayView(
    context: Context,
    private val onRegionsConfirmed: (List<Rect>) -> Unit,
    private val onCancelled: () -> Unit
) : View(context) {

    private enum class Handle {
        TOP_LEFT, TOP, TOP_RIGHT, RIGHT, BOTTOM_RIGHT, BOTTOM, BOTTOM_LEFT, LEFT
    }

    private enum class DragMode {
        NONE, CREATE, MOVE, RESIZE
    }

    private enum class ButtonAction(val label: String, val needsRegion: Boolean) {
        CONFIRM("确认翻译", true), DELETE_ACTIVE("删除选中", true), CLEAR_ALL("清空全部", true),
        SWITCH_SIDE("移至左侧", false), CANCEL("取消框选", false), OPEN_MENU("菜单", false)
    }

    private val density = resources.displayMetrics.density
    private val minSelectionWidthPx = 24f * density
    private val minSelectionHeightPx = 18f * density
    private val tapSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val handleRadiusPx = 7f * density
    private val handleHitRadiusPx = 24f * density

    private val scrimPaint = Paint().apply {
        color = Color.argb(135, 0, 0, 0)
    }

    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val activeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.parseColor("#3B82F6")
    }

    private val inactiveBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = Color.argb(210, 255, 255, 255)
    }

    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.parseColor("#2563EB")
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 15, 23, 42)
    }

    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12.5f * density
        textAlign = Paint.Align.CENTER
    }

    private val drawerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(238, 15, 23, 42)
    }

    private val btnSecondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 255, 255, 255)
    }

    private val btnPrimaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
    }

    private val btnDisabledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(60, 148, 163, 184)
    }

    private val btnTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val regions = mutableListOf<RectF>()
    private var activeIndex = -1
    private var draftRect: RectF? = null

    private var dragMode = DragMode.NONE
    private var activeHandle: Handle? = null
    private var isDrawerExpanded = false
    private var dockOnRight = true
    private var trackingControl = false
    private var pressedButton: ButtonAction? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private val locationOnScreen = IntArray(2)

    private val edgeHandleRect = RectF()
    private val quickConfirmRect = RectF()
    private val drawerToggleRect = RectF()
    private val drawerRect = RectF()
    private val drawerButtons = linkedMapOf(
        ButtonAction.CONFIRM to RectF(),
        ButtonAction.DELETE_ACTIVE to RectF(),
        ButtonAction.CLEAR_ALL to RectF(),
        ButtonAction.SWITCH_SIDE to RectF(),
        ButtonAction.CANCEL to RectF()
    )

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutControls()
    }

    private fun layoutControls() {
        val cy = height / 2f
        val handleWidth = min(36f * density, width.toFloat())
        val handleHeight = min((if (regions.isEmpty()) 84f else 132f) * density, height.toFloat())
        val edge = if (dockOnRight) width - handleWidth else 0f
        edgeHandleRect.set(edge, cy - handleHeight / 2, edge + handleWidth, cy + handleHeight / 2)
        drawerToggleRect.set(edgeHandleRect)
        quickConfirmRect.setEmpty()
        if (regions.isNotEmpty()) {
            quickConfirmRect.set(edgeHandleRect)
            quickConfirmRect.bottom = cy
            drawerToggleRect.top = cy
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            systemGestureExclusionRects = listOf(Rect().also { edgeHandleRect.roundOut(it) })
        }

        val panelHeightDp = 20f + drawerButtons.size * 42f + (drawerButtons.size - 1) * 8f
        val unit = minOf(density, height / panelHeightDp, width / 160f)
        val pad = 10f * unit
        val left = if (dockOnRight) width - pad - 140f * unit else pad
        val halfHeight = panelHeightDp * unit / 2
        drawerRect.set(left, cy - halfHeight, left + 140f * unit, cy + halfHeight)
        var top = drawerRect.top + pad
        for (rect in drawerButtons.values) {
            rect.set(left + pad, top, drawerRect.right - pad, top + 42f * unit)
            top += 50f * unit
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

        val radius = 8f * density
        regions.forEach { rect ->
            canvas.drawRoundRect(rect, radius, radius, clearPaint)
        }
        draftRect?.let { draft ->
            if (draft.width() > 4f && draft.height() > 4f) {
                canvas.drawRoundRect(draft, radius, radius, clearPaint)
            }
        }

        regions.forEachIndexed { index, rect ->
            val isActive = index == activeIndex
            canvas.drawRoundRect(
                rect,
                radius,
                radius,
                if (isActive) activeBorderPaint else inactiveBorderPaint
            )
            drawRegionBadge(canvas, rect, index + 1, isActive)
            if (isActive) {
                drawResizeHandles(canvas, rect)
            }
        }

        draftRect?.let { draft ->
            if (draft.width() > 4f && draft.height() > 4f) {
                canvas.drawRoundRect(draft, radius, radius, activeBorderPaint)
            }
        }

        drawTopHint(canvas)
        if (isDrawerExpanded) drawDrawer(canvas) else drawEdgeHandle(canvas)
    }

    private fun drawRegionBadge(canvas: Canvas, rect: RectF, number: Int, isActive: Boolean) {
        val badgeW = 24f * density
        val badgeH = 18f * density
        val left = rect.left + 4f * density
        val top = (rect.top - badgeH - 3f * density).coerceAtLeast(4f * density)
        val badgeRect = RectF(left, top, left + badgeW, top + badgeH)
        badgeBgPaint.color = if (isActive) Color.parseColor("#2563EB") else Color.argb(200, 51, 65, 85)
        canvas.drawRoundRect(badgeRect, 5f * density, 5f * density, badgeBgPaint)
        val fm = badgeTextPaint.fontMetrics
        val baseline = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText("#$number", badgeRect.centerX(), baseline, badgeTextPaint)
    }

    private fun drawResizeHandles(canvas: Canvas, rect: RectF) {
        for ((_, hx, hy) in handlePoints(rect)) {
            canvas.drawCircle(hx, hy, handleRadiusPx, handleFillPaint)
            canvas.drawCircle(hx, hy, handleRadiusPx, handleStrokePaint)
        }
    }

    private fun handlePoints(rect: RectF): List<Triple<Handle, Float, Float>> = listOf(
        Triple(Handle.TOP_LEFT, rect.left, rect.top),
        Triple(Handle.TOP, rect.centerX(), rect.top),
        Triple(Handle.TOP_RIGHT, rect.right, rect.top),
        Triple(Handle.RIGHT, rect.right, rect.centerY()),
        Triple(Handle.BOTTOM_RIGHT, rect.right, rect.bottom),
        Triple(Handle.BOTTOM, rect.centerX(), rect.bottom),
        Triple(Handle.BOTTOM_LEFT, rect.left, rect.bottom),
        Triple(Handle.LEFT, rect.left, rect.centerY())
    )

    private fun drawTopHint(canvas: Canvas) {
        val label = if (regions.isEmpty()) {
            "拖动画面建框（支持多框）· 侧边把手可展开菜单"
        } else {
            "可调大小/继续建框 · 点侧边「译」或滑出菜单确认"
        }
        val textWidth = hintTextPaint.measureText(label)
        val pillWidth = (textWidth + 28 * density).coerceAtMost(width - 24f * density)
        val pillHeight = 30 * density
        val cx = width / 2f
        val top = 40 * density
        val pillRect = RectF(cx - pillWidth / 2f, top, cx + pillWidth / 2f, top + pillHeight)

        canvas.drawRoundRect(pillRect, pillHeight / 2f, pillHeight / 2f, hintBgPaint)
        val fm = hintTextPaint.fontMetrics
        val baseline = pillRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, cx, baseline, hintTextPaint)
    }

    private fun drawEdgeHandle(canvas: Canvas) {
        val dragging = dragMode != DragMode.NONE
        val radius = 14f * density
        drawerBgPaint.alpha = if (dragging) 110 else 238
        canvas.drawRoundRect(edgeHandleRect, radius, radius, drawerBgPaint)
        btnTextPaint.alpha = if (dragging) 110 else 255
        if (regions.isNotEmpty()) {
            btnPrimaryPaint.alpha = btnTextPaint.alpha
            canvas.drawRoundRect(quickConfirmRect, radius, radius, btnPrimaryPaint)
            drawHandleLabel(canvas, quickConfirmRect, "译", "(${regions.size})")
        }
        drawHandleLabel(canvas, drawerToggleRect, if (dockOnRight) "◀" else "▶", ButtonAction.OPEN_MENU.label)
    }

    private fun drawHandleLabel(canvas: Canvas, rect: RectF, symbol: String, caption: String) {
        val unit = minOf(density, rect.width() / 36f, rect.height() / 40f)
        btnTextPaint.textSize = 16f * unit
        drawControlText(canvas, symbol, rect.centerX(), rect.centerY() - 8f * unit)
        btnTextPaint.textSize = 11f * unit
        drawControlText(canvas, caption, rect.centerX(), rect.centerY() + 10f * unit)
    }

    private fun drawControlText(canvas: Canvas, text: String, x: Float, centerY: Float) {
        val baseline = centerY - (btnTextPaint.ascent() + btnTextPaint.descent()) / 2f
        canvas.drawText(text, x, baseline, btnTextPaint)
    }

    private fun drawDrawer(canvas: Canvas) {
        val unit = drawerRect.width() / 140f
        drawerBgPaint.alpha = 238
        btnPrimaryPaint.alpha = 255
        canvas.drawRoundRect(drawerRect, 18f * unit, 18f * unit, drawerBgPaint)
        btnTextPaint.textSize = 13f * unit
        for ((action, rect) in drawerButtons) {
            val enabled = isEnabledAction(action)
            val background = when {
                !enabled -> btnDisabledPaint
                action == ButtonAction.CONFIRM -> btnPrimaryPaint
                else -> btnSecondaryPaint
            }
            val label = when {
                action == ButtonAction.CONFIRM && enabled -> "${action.label} (${regions.size})"
                action == ButtonAction.SWITCH_SIDE && !dockOnRight -> "移至右侧"
                else -> action.label
            }
            canvas.drawRoundRect(rect, 12f * unit, 12f * unit, background)
            btnTextPaint.alpha = if (enabled) 255 else 130
            drawControlText(canvas, label, rect.centerX(), rect.centerY())
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                lastX = x
                lastY = y

                if (isDrawerExpanded || edgeHandleRect.contains(x, y)) {
                    trackingControl = !isDrawerExpanded || drawerRect.contains(x, y)
                    pressedButton = hitControl(x, y)
                    if (!trackingControl) {
                        isDrawerExpanded = false
                        invalidate()
                    }
                    return true
                }

                if (activeIndex in regions.indices) {
                    val handle = hitHandle(regions[activeIndex], x, y)
                    if (handle != null) {
                        activeHandle = handle
                        dragMode = DragMode.RESIZE
                        invalidate()
                        return true
                    }
                }

                val hitIdx = regions.indexOfLast { it.contains(x, y) }
                if (hitIdx >= 0) {
                    activeIndex = hitIdx
                    dragMode = DragMode.MOVE
                    invalidate()
                    return true
                }

                // 点击空白区域：开始拉出新的选框
                dragMode = DragMode.CREATE
                draftRect = RectF(x, y, x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val released = event.actionMasked == MotionEvent.ACTION_UP
                if (dragMode == DragMode.NONE) {
                    if (trackingControl) updateControlGesture(x, y, released)
                    return true
                }

                when (dragMode) {
                    DragMode.CREATE -> {
                        val draft = checkNotNull(draftRect)
                        draft.set(
                            min(downX, x).coerceIn(0f, width.toFloat()),
                            min(downY, y).coerceIn(0f, height.toFloat()),
                            max(downX, x).coerceIn(0f, width.toFloat()),
                            max(downY, y).coerceIn(0f, height.toFloat())
                        )
                        if (released && draft.width() >= minSelectionWidthPx && draft.height() >= minSelectionHeightPx) {
                            regions.add(draft)
                            activeIndex = regions.lastIndex
                            layoutControls()
                        }
                    }
                    DragMode.MOVE -> {
                        val rect = regions[activeIndex]
                        val dx = (x - lastX).coerceIn(-rect.left, width - rect.right)
                        val dy = (y - lastY).coerceIn(-rect.top, height - rect.bottom)
                        rect.offset(dx, dy)
                    }
                    DragMode.RESIZE -> {
                        if (x != lastX || y != lastY) resizeRect(regions[activeIndex], checkNotNull(activeHandle), x, y)
                    }
                    DragMode.NONE -> Unit
                }
                lastX = x
                lastY = y
                if (released) {
                    draftRect = null
                    activeHandle = null
                    dragMode = DragMode.NONE
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                trackingControl = false
                pressedButton = null
                draftRect = null
                dragMode = DragMode.NONE
                activeHandle = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateControlGesture(x: Float, y: Float, released: Boolean) {
        val dx = x - downX
        val dy = y - downY
        val inward = if (dockOnRight) -dx else dx
        val swipe = if (isDrawerExpanded) inward < -24f * density else inward > 20f * density
        if (abs(dx) > tapSlop || abs(dy) > tapSlop) pressedButton = null
        if (swipe && abs(dx) > abs(dy)) {
            isDrawerExpanded = !isDrawerExpanded
            trackingControl = false
            pressedButton = null
            invalidate()
        } else if (released) {
            val button = pressedButton
            trackingControl = false
            pressedButton = null
            if (button != null && hitControl(x, y) == button) handleButtonAction(button)
        }
    }

    private fun isEnabledAction(action: ButtonAction) = !action.needsRegion || regions.isNotEmpty()

    private fun hitControl(x: Float, y: Float): ButtonAction? {
        if (isDrawerExpanded) {
            return drawerButtons.entries.firstOrNull { (action, rect) ->
                rect.contains(x, y) && isEnabledAction(action)
            }?.key
        }
        return when {
            quickConfirmRect.contains(x, y) -> ButtonAction.CONFIRM
            drawerToggleRect.contains(x, y) -> ButtonAction.OPEN_MENU
            else -> null
        }
    }

    private fun handleButtonAction(action: ButtonAction) {
        when (action) {
            ButtonAction.OPEN_MENU -> {
                isDrawerExpanded = true
                invalidate()
            }
            ButtonAction.SWITCH_SIDE -> {
                dockOnRight = !dockOnRight
                layoutControls()
                invalidate()
            }
            ButtonAction.CANCEL -> onCancelled()
            ButtonAction.DELETE_ACTIVE -> {
                regions.removeAt(activeIndex)
                activeIndex = regions.lastIndex
                layoutControls()
                invalidate()
            }
            ButtonAction.CLEAR_ALL -> {
                regions.clear()
                activeIndex = -1
                layoutControls()
                invalidate()
            }
            ButtonAction.CONFIRM -> {
                getLocationOnScreen(locationOnScreen)
                val offsetX = locationOnScreen[0]
                val offsetY = locationOnScreen[1]
                val screenRects = regions.map { r ->
                    Rect(
                        r.left.roundToInt() + offsetX,
                        r.top.roundToInt() + offsetY,
                        r.right.roundToInt() + offsetX,
                        r.bottom.roundToInt() + offsetY
                    )
                }
                onRegionsConfirmed(screenRects)
            }
        }
    }

    private fun hitHandle(rect: RectF, x: Float, y: Float): Handle? {
        var bestHandle: Handle? = null
        var bestDist = handleHitRadiusPx
        for ((handle, hx, hy) in handlePoints(rect)) {
            val d = hypot((x - hx).toDouble(), (y - hy).toDouble()).toFloat()
            if (d <= bestDist) {
                bestDist = d
                bestHandle = handle
            }
        }
        return bestHandle
    }

    private fun resizeRect(rect: RectF, handle: Handle, rawX: Float, rawY: Float) {
        val x = rawX.coerceIn(0f, width.toFloat())
        val y = rawY.coerceIn(0f, height.toFloat())

        when (handle) {
            Handle.TOP_LEFT -> {
                rect.left = min(x, rect.right - minSelectionWidthPx)
                rect.top = min(y, rect.bottom - minSelectionHeightPx)
            }
            Handle.TOP -> {
                rect.top = min(y, rect.bottom - minSelectionHeightPx)
            }
            Handle.TOP_RIGHT -> {
                rect.right = max(x, rect.left + minSelectionWidthPx)
                rect.top = min(y, rect.bottom - minSelectionHeightPx)
            }
            Handle.RIGHT -> {
                rect.right = max(x, rect.left + minSelectionWidthPx)
            }
            Handle.BOTTOM_RIGHT -> {
                rect.right = max(x, rect.left + minSelectionWidthPx)
                rect.bottom = max(y, rect.top + minSelectionHeightPx)
            }
            Handle.BOTTOM -> {
                rect.bottom = max(y, rect.top + minSelectionHeightPx)
            }
            Handle.BOTTOM_LEFT -> {
                rect.left = min(x, rect.right - minSelectionWidthPx)
                rect.bottom = max(y, rect.top + minSelectionHeightPx)
            }
            Handle.LEFT -> {
                rect.left = min(x, rect.right - minSelectionWidthPx)
            }
        }
    }
}
