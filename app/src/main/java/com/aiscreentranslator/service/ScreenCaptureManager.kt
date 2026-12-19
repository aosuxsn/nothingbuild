package com.aiscreentranslator.service

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import com.aiscreentranslator.domain.capture.FrameChangeDetector
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 10-16 compliant MediaProjection screen capture engine.
 * - Registers MediaProjection.Callback BEFORE createVirtualDisplay() (required on Android 14+)
 * - Respects FLAG_SECURE and notifies the caller when protected content is displayed (never attempts bypass)
 * - Handles screen rotation / captured content resize cleanly
 * - Never persists screenshots to disk
 */
class ScreenCaptureManager(
    private val context: Context,
    private val onProjectionStopped: () -> Unit,
    private val onProtectedContentDetected: (Boolean) -> Unit
) {
    private val mediaProjectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var currentWidth: Int = 0
    private var currentHeight: Int = 0
    private var currentDensityDpi: Int = DisplayMetrics.DENSITY_DEFAULT

    private val isActive = AtomicBoolean(false)
    private val isContentVisible = AtomicBoolean(true)
    private val frameChangeDetector = FrameChangeDetector()
    private val lock = Any()
    private var lastCachedBitmap: Bitmap? = null
    private var lastCachedSignature: FrameChangeDetector.FrameSignature? = null

    data class CapturedFrame(
        val bitmap: Bitmap,
        val signature: FrameChangeDetector.FrameSignature,
        val isLikelyProtected: Boolean
    )

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stop()
            onProjectionStopped()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width > 0 && height > 0 && (width != currentWidth || height != currentHeight)) {
                recreateSurface(width, height)
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            isContentVisible.set(isVisible)
            onProtectedContentDetected(!isVisible)
        }
    }

    /**
     * Starts MediaProjection after Foreground Service with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
     * has already been started.
     */
    fun start(resultCode: Int, data: Intent): Boolean {
        stop()

        val projection = runCatching {
            mediaProjectionManager.getMediaProjection(resultCode, data)
        }.getOrNull() ?: return false

        val thread = HandlerThread("ScreenCaptureThread").apply { start() }
        val handler = Handler(thread.looper)

        val (width, height, dpi) = resolveDisplayMetrics()
        currentWidth = width
        currentHeight = height
        currentDensityDpi = dpi

        // createVirtualDisplay()/registerCallback() can throw (SecurityException on a reused/expired token,
        // IllegalStateException, ...). Report failure to the caller instead of crashing the whole app.
        return try {
            synchronized(lock) {
                captureThread = thread
                captureHandler = handler
                mediaProjection = projection
                isContentVisible.set(true)

                // Mandatory on Android 14/15/16: register callback BEFORE creating VirtualDisplay
                projection.registerCallback(projectionCallback, handler)

                val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
                imageReader = reader
                virtualDisplay = projection.createVirtualDisplay(
                    "AIScreenTranslatorDisplay",
                    width,
                    height,
                    dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler
                )
                isActive.set(true)
            }
            true
        } catch (t: Throwable) {
            Log.e("ScreenCaptureManager", "Unable to start screen capture", t)
            stop()
            false
        }
    }

    fun handleConfigurationChanged() {
        if (!isActive.get()) return
        val (width, height, dpi) = resolveDisplayMetrics()
        if (width != currentWidth || height != currentHeight) {
            currentDensityDpi = dpi
            recreateSurface(width, height)
        }
    }

    /**
     * Acquires the latest screen frame as an ARGB_8888 Bitmap and computes its lightweight luminance signature.
     * When [allowCachedFallback] is true and Android produced no new frame (100% static screen), returns a copy
     * of the most recent captured frame so startup / instant scans appear immediately without failing!
     * Caller is responsible for recycling [CapturedFrame.bitmap] after OCR finishes.
     */
    fun captureLatestFrame(allowCachedFallback: Boolean = false): CapturedFrame? {
        if (!isActive.get()) return null
        if (!isContentVisible.get()) {
            onProtectedContentDetected(true)
            return null
        }

        synchronized(lock) {
            val reader = imageReader ?: return null
            val image = runCatching { reader.acquireLatestImage() }.getOrNull()
            if (image == null) {
                if (allowCachedFallback) {
                    val cachedBmp = lastCachedBitmap
                    val cachedSig = lastCachedSignature
                    if (cachedBmp != null && !cachedBmp.isRecycled && cachedSig != null) {
                        val copy = runCatching { cachedBmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                        if (copy != null) {
                            return CapturedFrame(
                                bitmap = copy,
                                signature = cachedSig,
                                isLikelyProtected = cachedSig.isLikelyProtectedOrBlank
                            )
                        }
                    }
                }
                return null
            }

            return try {
                val plane = image.planes.firstOrNull() ?: return null
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val width = image.width
                val height = image.height
                val rowPadding = rowStride - pixelStride * width

                val paddedWidth = width + rowPadding / pixelStride
                val paddedBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                paddedBitmap.copyPixelsFromBuffer(buffer)

                val finalBitmap = if (paddedWidth != width) {
                    val cropped = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
                    paddedBitmap.recycle()
                    cropped
                } else {
                    paddedBitmap
                }

                val pixels = IntArray(width * height)
                finalBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                val signature = frameChangeDetector.extractSignature(pixels, width, height)
                val protectedLikely = signature.isLikelyProtectedOrBlank

                if (protectedLikely) {
                    onProtectedContentDetected(true)
                } else {
                    onProtectedContentDetected(false)
                    // Update single cached frame for instant static-screen fallback
                    val prev = lastCachedBitmap
                    lastCachedBitmap = runCatching { finalBitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                    lastCachedSignature = signature
                    if (prev != null && !prev.isRecycled) prev.recycle()
                }

                CapturedFrame(
                    bitmap = finalBitmap,
                    signature = signature,
                    isLikelyProtected = protectedLikely
                )
            } finally {
                image.close()
            }
        }
    }

    fun isRunning(): Boolean = isActive.get()

    fun getCaptureWidth(): Int = currentWidth
    fun getCaptureHeight(): Int = currentHeight

    fun stop() {
        isActive.set(false)
        synchronized(lock) {
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null

            runCatching { imageReader?.close() }
            imageReader = null

            runCatching {
                mediaProjection?.unregisterCallback(projectionCallback)
                mediaProjection?.stop()
            }
            mediaProjection = null

            lastCachedBitmap?.let { if (!it.isRecycled) it.recycle() }
            lastCachedBitmap = null
            lastCachedSignature = null

            runCatching { captureThread?.quitSafely() }
            captureThread = null
            captureHandler = null
        }
    }

    private fun recreateSurface(newWidth: Int, newHeight: Int) {
        synchronized(lock) {
            if (!isActive.get()) return
            currentWidth = newWidth
            currentHeight = newHeight

            lastCachedBitmap?.let { if (!it.isRecycled) it.recycle() }
            lastCachedBitmap = null
            lastCachedSignature = null

            val oldReader = imageReader
            val newReader = ImageReader.newInstance(newWidth, newHeight, PixelFormat.RGBA_8888, 2)
            imageReader = newReader

            virtualDisplay?.resize(newWidth, newHeight, currentDensityDpi)
            virtualDisplay?.surface = newReader.surface
            runCatching { oldReader?.close() }
        }
    }

    private fun resolveDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val densityDpi = Resources.getSystem().displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), densityDpi)
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Triple(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1), metrics.densityDpi)
        }
    }
}
