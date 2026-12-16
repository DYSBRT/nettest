package com.efira.app.ui.shot

import android.graphics.Bitmap
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/*
 * Reads full-page frames (ShotScroll) into memory. GraphicsLayer.toImageBitmap returns a GPU bitmap whose readback runs
 * on the RenderThread, 8–15 ms a frame on a Tensor G4, stalling the screen's own frames. Here the pages are drawn by
 * their own renderer into CPU-readable buffers and copied out on a separate thread.
 */

/** Page frames, one at a time: each bitmap belongs to the caller until the next read or [close]. */
internal interface ShotFrames {
    /** The [layer] as last recorded (this frame); called on the main thread. */
    suspend fun read(layer: GraphicsLayer): Bitmap

    fun close()
}

internal fun shotFrames(density: Density): ShotFrames = if (Build.VERSION.SDK_INT >= 29) ReadFrames(density) else CopiedFrames()

/** Android 9: reads back through GraphicsLayer.toImageBitmap. */
private class CopiedFrames : ShotFrames {
    private var last: Bitmap? = null

    override suspend fun read(layer: GraphicsLayer): Bitmap {
        val drawn = layer.toImageBitmap().asAndroidBitmap()
        val frame = withContext(Dispatchers.Default) { if (drawn.config == Bitmap.Config.HARDWARE) drawn.copy(Bitmap.Config.ARGB_8888, false) else drawn }
        last?.recycle()
        last = frame
        return frame
    }

    override fun close() {
        last?.recycle()
        last = null
    }
}

/**
 * Android 10+: draws the layer with its own [HardwareRenderer] into a CPU-readable [ImageReader] and copies it into one
 * bitmap on a separate thread. The RenderThread only draws, as for a screen frame.
 */
@RequiresApi(29)
private class ReadFrames(private val density: Density) : ShotFrames {
    private val thread = HandlerThread("EfiraShotFrames").apply { start() }
    private val handler = Handler(thread.looper)
    private val root = RenderNode("EfiraShotFrames").apply { setForceDarkAllowed(false) }
    private val renderer = HardwareRenderer().apply {
        setContentRoot(root)
        isOpaque = false
        // No light source, as with GraphicsLayer.toImageBitmap, so the full page has no shadows.
        setLightSourceGeometry(0f, 0f, 0f, 0f)
        setLightSourceAlpha(0f, 0f)
    }
    private var reader: ImageReader? = null
    private var frame: Bitmap? = null
    private var packed: ByteBuffer? = null
    private val waiting = AtomicReference<CancellableContinuation<Bitmap>?>(null)

    override suspend fun read(layer: GraphicsLayer): Bitmap {
        val width = layer.size.width.coerceAtLeast(1)
        val height = layer.size.height.coerceAtLeast(1)
        if (frame?.let { it.width == width && it.height == height } != true) open(width, height)
        return suspendCancellableCoroutine { going ->
            waiting.set(going)
            going.invokeOnCancellation { waiting.compareAndSet(going, null) }
            val canvas = root.beginRecording(width, height)
            try {
                CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(canvas), Size(width.toFloat(), height.toFloat())) { drawLayer(layer) }
            } finally {
                root.endRecording()
            }
            // Drawn on the RenderThread; the reader's thread fills [frame] and resumes this.
            val synced = renderer.createRenderRequest().syncAndDraw()
            if (synced and NOT_DRAWN != 0 && waiting.compareAndSet(going, null)) going.resumeWithException(IllegalStateException("frame not drawn ($synced)"))
        }
    }

    /** Opens a reader (and frame) of the layer's size: the first time, or after a size change. */
    private fun open(width: Int, height: Int) {
        reader?.let { old -> handler.post { old.close() } }
        frame?.let { old -> handler.post { old.recycle() } }
        val fresh = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        fresh.setOnImageAvailableListener({ ready ->
            val image = runCatching { ready.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            val going = waiting.getAndSet(null)
            try {
                if (going != null) {
                    copy(image, bitmap)
                    going.resume(bitmap)
                }
            } catch (failure: Throwable) {
                going?.resumeWithException(failure)
            } finally {
                image.close()
            }
        }, handler)
        root.setPosition(0, 0, width, height)
        renderer.setSurface(fresh.surface)
        reader = fresh
        frame = bitmap
    }

    /** Copies the image into [into]: in one go when the buffer's row stride matches the bitmap's, else row by row. */
    private fun copy(image: Image, into: Bitmap) {
        val plane = image.planes[0]
        val source = plane.buffer
        val stride = plane.rowStride
        val row = into.width * 4
        source.rewind()
        if (stride == row && source.remaining() >= into.byteCount) {
            into.copyPixelsFromBuffer(source)
            return
        }
        val rows = into.height
        val out = packed?.takeIf { it.capacity() == row * rows } ?: ByteBuffer.allocateDirect(row * rows).also { packed = it }
        out.clear()
        for (y in 0 until rows) {
            source.limit(y * stride + row)
            source.position(y * stride)
            out.put(source)
        }
        out.flip()
        into.copyPixelsFromBuffer(out)
    }

    override fun close() {
        waiting.getAndSet(null)?.cancel()
        renderer.destroy()
        root.discardDisplayList()
        val reader = reader
        val frame = frame
        this.reader = null
        this.frame = null
        handler.post {
            reader?.close()
            frame?.recycle()
            packed = null
            thread.quitSafely()
        }
    }

    private companion object {
        const val NOT_DRAWN = HardwareRenderer.SYNC_FRAME_DROPPED or HardwareRenderer.SYNC_LOST_SURFACE_REWARD_IF_FOUND or HardwareRenderer.SYNC_CONTEXT_IS_STOPPED
    }
}
