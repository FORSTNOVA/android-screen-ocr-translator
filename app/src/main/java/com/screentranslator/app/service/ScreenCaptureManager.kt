package com.screentranslator.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

class ScreenCaptureManager(
    private val context: Context,
    private val mediaProjection: MediaProjection,
    private val onProjectionStopped: () -> Unit
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var densityDpi = 0

    private var frameNotifications = Channel<Unit>(Channel.CONFLATED)
    private var justResized = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            release()
            onProjectionStopped()
        }
    }

    init {
        mediaProjection.registerCallback(projectionCallback, handler)
        refreshScreenMetrics()
    }

    @SuppressLint("WrongConstant")
    fun refreshScreenMetrics() {
        val (w, h, dpi) = readScreenMetrics()
        if (imageReader != null && w == screenWidth && h == screenHeight && dpi == densityDpi) return

        closeReader()
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val notifications = Channel<Unit>(Channel.CONFLATED)
        try {
            reader.setOnImageAvailableListener({ notifications.trySend(Unit) }, handler)
            val display = virtualDisplay
            if (display != null) {
                try {
                    display.resize(w, h, dpi)
                    display.surface = reader.surface
                } catch (failure: RuntimeException) {
                    Log.w("ScreenCaptureManager", "调整虚拟显示失败，尝试重建 (${w}x${h}, ${dpi}dpi)", failure)
                    display.release()
                    virtualDisplay = null
                }
            }
            if (virtualDisplay == null) {
                virtualDisplay = checkNotNull(mediaProjection.createVirtualDisplay(
                    "ScreenTranslatorCapture", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface, null, handler
                )) { "无法创建截屏虚拟显示" }
            }
            imageReader = reader
            frameNotifications = notifications
            screenWidth = w
            screenHeight = h
            densityDpi = dpi
            justResized = true
        } finally {
            if (imageReader !== reader) {
                reader.setOnImageAvailableListener(null, null)
                reader.close()
            }
        }
    }

    fun drainStaleFrames() {
        val reader = checkNotNull(imageReader) { "截屏读取器尚未就绪" }
        frameNotifications.tryReceive()
        while (true) {
            val image = reader.acquireLatestImage() ?: break
            image.close()
        }
    }

    suspend fun captureSingleFrame(): Bitmap? {
        refreshScreenMetrics()
        val reader = checkNotNull(imageReader)
        val notifications = frameNotifications
        val resized = justResized
        if (!resized) notifications.tryReceive()
        var image: Image? = null
        try {
            withTimeoutOrNull(if (resized) 1200L else 500L) {
                while (image == null) {
                    notifications.receive()
                    image = reader.acquireLatestImage()
                }
            }
            // 静态画面可能只在蒙层消失时提交过一帧，其回调早于本次等待。
            if (image == null && !resized) image = reader.acquireLatestImage()
            val frame = image ?: return null
            justResized = false
            return imageToBitmap(frame)
        } finally {
            image?.close()
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * screenWidth

        val paddedBitmap = Bitmap.createBitmap(
            screenWidth + rowPadding / pixelStride,
            screenHeight,
            Bitmap.Config.ARGB_8888
        )
        var result: Bitmap? = null
        try {
            paddedBitmap.copyPixelsFromBuffer(buffer)
            result = if (rowPadding == 0) {
                paddedBitmap
            } else {
                Bitmap.createBitmap(paddedBitmap, 0, 0, screenWidth, screenHeight)
            }
            return result
        } finally {
            if (result !== paddedBitmap) paddedBitmap.recycle()
        }
    }

    private fun readScreenMetrics(): Triple<Int, Int, Int> {
        val dpi = context.resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), dpi)
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics().also {
                windowManager.defaultDisplay.getRealMetrics(it)
            }
            Triple(metrics.widthPixels, metrics.heightPixels, dpi)
        }
    }

    private fun closeReader() {
        frameNotifications.close(IllegalStateException("截屏读取器已更换或关闭，请重新截屏"))
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
    }

    fun release() {
        virtualDisplay?.release()
        virtualDisplay = null
        closeReader()
        runCatching { mediaProjection.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection.stop() }
    }
}
