package com.efira.app.ui.modem

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.efira.app.modem.log.IndoorStep
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Indoor floor plans and routes in app storage. A picked plan (an image or a PDF's first page) is stored as the log
 * stores it, at most [MAX_SIDE] px on its longer side and rotated upright, so routes and walk pins share its pixel
 * space. `indoor/plans/<id>.json` names a plan and its image; `indoor/routes.json` lists the routes.
 */
internal object IndoorFiles {
    /** Longest side of a plan, px: a 3072 × 2200 bitmap is some 27 MB in memory. */
    const val MAX_SIDE = 3072

    private fun dir(context: Context) = File(context.filesDir, "indoor").apply { mkdirs() }
    private fun plans(context: Context) = File(dir(context), "plans").apply { mkdirs() }

    /** Imports the picked file as a stored plan; throws when it is neither an image nor a PDF. */
    fun import(context: Context, uri: Uri): IndoorStep.Plan {
        val resolver = context.contentResolver
        val type = resolver.getType(uri).orEmpty()
        val fileName = displayName(context, uri)
        val name = fileName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Floor plan"
        val pdf = type == "application/pdf" || fileName?.endsWith(".pdf", true) == true
        val picture = if (pdf) pdfPage(context, uri) else decode(context, uri)
        val scaled = fit(picture)
        // Line drawings stay sharp as PNG; a photo of a plan is smaller as JPEG.
        val png = pdf || type == "image/png" || type == "image/gif" || type == "image/webp"
        val bytes = ByteArrayOutputStream().use { out ->
            if (png) {
                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            } else {
                // JPEG has no alpha: transparent areas become white, as on paper.
                val flat = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
                Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(scaled, 0f, 0f, null) }
                flat.compress(Bitmap.CompressFormat.JPEG, 90, out)
                flat.recycle()
            }
            out.toByteArray()
        }
        val plan = IndoorStep.Plan(idOf(bytes), name, scaled.width, scaled.height, bytes)
        if (scaled !== picture) scaled.recycle()
        picture.recycle()
        save(context, plan)
        return plan
    }

    /** A stored plan by ID; null when it is gone. */
    fun plan(context: Context, id: Long): IndoorStep.Plan? = runCatching {
        val meta = JSONObject(File(plans(context), "${hex(id)}.json").readText())
        val image = File(plans(context), meta.getString("image")).readBytes()
        IndoorStep.Plan(id, meta.getString("name"), meta.getInt("width"), meta.getInt("height"), image)
    }.getOrNull()

    /** Stores a log's plan among the plans, so a route can be drawn on it. */
    fun save(context: Context, plan: IndoorStep.Plan) {
        val png = plan.image.size > 8 && plan.image[1] == 'P'.code.toByte() && plan.image[2] == 'N'.code.toByte()
        val image = "${hex(plan.id)}.${if (png) "png" else "jpg"}"
        val file = File(plans(context), image)
        if (!file.exists()) file.writeBytes(plan.image)
        File(plans(context), "${hex(plan.id)}.json").writeText(
            JSONObject().put("name", plan.name).put("width", plan.width).put("height", plan.height).put("image", image).toString(),
        )
    }

    /** [plan]'s bitmap for drawing, at most [MAX_SIDE] px on its longer side. */
    fun bitmap(plan: IndoorStep.Plan): Bitmap? = runCatching {
        BitmapFactory.decodeByteArray(plan.image, 0, plan.image.size, BitmapFactory.Options().apply { inMutable = false })
    }.getOrNull()

    // ── Routes ────────────────────────────────────────────────────────────

    /** A route: points on a plan to walk to in order, drawn before the walk. */
    class Route(val name: String, val plan: Long, val points: List<Pair<Float, Float>>)

    fun routes(context: Context): List<Route> = runCatching {
        val array = JSONArray(File(dir(context), "routes.json").readText())
        List(array.length()) { index ->
            val route = array.getJSONObject(index)
            val points = route.getJSONArray("points")
            Route(
                route.getString("name"), route.getString("plan").toULong(16).toLong(),
                List(points.length()) { at -> points.getJSONArray(at).let { it.getDouble(0).toFloat() to it.getDouble(1).toFloat() } },
            )
        }
    }.getOrDefault(emptyList())

    /** Saves [route], replacing one with the same name. */
    fun saveRoute(context: Context, route: Route) = writeRoutes(context, routes(context).filter { it.name != route.name } + route)

    fun deleteRoute(context: Context, name: String) = writeRoutes(context, routes(context).filter { it.name != name })

    private fun writeRoutes(context: Context, routes: List<Route>) {
        val array = JSONArray()
        for (route in routes.sortedBy { it.name.lowercase() }) {
            val points = JSONArray()
            for ((x, y) in route.points) points.put(JSONArray().put(x.toDouble()).put(y.toDouble()))
            array.put(JSONObject().put("name", route.name).put("plan", hex(route.plan)).put("points", points))
        }
        File(dir(context), "routes.json").writeText(array.toString())
    }

    // ── Pictures ──────────────────────────────────────────────────────────

    /** Decodes the image upright: ImageDecoder applies EXIF orientation; BitmapFactory (before Android 9) doesn't. */
    private fun decode(context: Context, uri: Uri): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val side = max(info.size.width, info.size.height)
                if (side > MAX_SIDE * 2) {
                    val ratio = MAX_SIDE * 2f / side
                    decoder.setTargetSize((info.size.width * ratio).roundToInt().coerceAtLeast(1), (info.size.height * ratio).roundToInt().coerceAtLeast(1))
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: throw IllegalArgumentException("not a picture")
    }

    /** A PDF's first page on white, [MAX_SIDE] px on its longer side. */
    private fun pdfPage(context: Context, uri: Uri): Bitmap {
        val descriptor: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalArgumentException("no file")
        descriptor.use {
            PdfRenderer(it).use { renderer ->
                if (renderer.pageCount == 0) throw IllegalArgumentException("an empty PDF")
                renderer.openPage(0).use { page ->
                    val ratio = MAX_SIDE.toFloat() / max(page.width, page.height)
                    val bitmap = Bitmap.createBitmap((page.width * ratio).roundToInt().coerceAtLeast(1), (page.height * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bitmap
                }
            }
        }
    }

    private fun fit(picture: Bitmap): Bitmap {
        val side = max(picture.width, picture.height)
        if (side <= MAX_SIDE) return picture
        val ratio = MAX_SIDE.toFloat() / side
        return Bitmap.createScaledBitmap(picture, (picture.width * ratio).roundToInt().coerceAtLeast(1), (picture.height * ratio).roundToInt().coerceAtLeast(1), true)
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    /** A plan's ID from the image's CRC and length, so the same image is the same plan. */
    private fun idOf(bytes: ByteArray): Long {
        val crc = CRC32().apply { update(bytes) }.value
        return (crc shl 32) or (bytes.size.toLong() and 0xFFFFFFFFL)
    }

    private fun hex(id: Long) = id.toULong().toString(16).padStart(16, '0')
}
