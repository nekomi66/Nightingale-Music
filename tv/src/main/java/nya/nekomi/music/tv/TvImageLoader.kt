package nya.nekomi.music.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import okhttp3.Request
import java.util.concurrent.Executors

/**
 * Low-memory, 60-FPS-friendly image loader & dominant-color extractor tuned for
 * Android 4.4+ TV boxes (512 MB - 2 GB RAM).
 */
object TvImageLoader {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(3)

    private val maxCacheKb: Int = ((Runtime.getRuntime().maxMemory() / 1024L) / 10L)
        .toInt()
        .coerceIn(6 * 1024, 24 * 1024)

    private val cache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(
        url: String,
        target: ImageView,
        sizePx: Int = 260,
        cornerRadiusPx: Float = 18f,
        onLoaded: ((Bitmap) -> Unit)? = null,
    ) {
        target.tag = url
        if (url.isBlank()) {
            target.setImageResource(R.mipmap.ic_launcher)
            return
        }
        val key = "$url@$sizePx#$cornerRadiusPx"
        cache.get(key)?.let { cached ->
            target.setImageBitmap(cached)
            onLoaded?.invoke(cached)
            return
        }
        target.setImageDrawable(null)
        executor.execute {
            // Lazy cancellation: if the RecyclerView recycled this ImageView before a worker picked it up, skip network fetch.
            if (target.tag != url) return@execute
            val bmp = fetchAndDecode(url, sizePx, cornerRadiusPx) ?: return@execute
            cache.put(key, bmp)
            mainHandler.post {
                if (target.tag == url) {
                    target.setImageBitmap(bmp)
                    onLoaded?.invoke(bmp)
                }
            }
        }
    }

    private fun fetchAndDecode(url: String, targetSize: Int, cornerRadiusPx: Float): Bitmap? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "NightingaleTV/${BuildConfig.VERSION_NAME}")
                .build()
            val bytes = TvHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body()?.bytes()
            } ?: return@runCatching null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (bounds.outWidth / sample > targetSize * 2 && bounds.outHeight / sample > targetSize * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@runCatching null
            if (cornerRadiusPx <= 0f) {
                raw
            } else {
                val rounded = toRoundedSquare(raw, targetSize, cornerRadiusPx)
                if (rounded !== raw) raw.recycle()
                rounded
            }
        }.getOrNull()
    }

    private fun toRoundedSquare(src: Bitmap, outSize: Int, radius: Float): Bitmap {
        val output = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, outSize.toFloat(), outSize.toFloat())
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val minDim = minOf(src.width, src.height)
        val dx = (src.width - minDim) / 2
        val dy = (src.height - minDim) / 2
        canvas.drawBitmap(src, Rect(dx, dy, dx + minDim, dy + minDim), Rect(0, 0, outSize, outSize), paint)
        return output
    }

    /** Samples an album cover for a tasteful Apple TV aurora accent color. */
    fun extractAuroraColor(bitmap: Bitmap): Int {
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L
        val stepX = (bitmap.width / 8).coerceAtLeast(1)
        val stepY = (bitmap.height / 8).coerceAtLeast(1)
        var y = stepY / 2
        while (y < bitmap.height) {
            var x = stepX / 2
            while (x < bitmap.width) {
                val c = bitmap.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val sat = maxOf(r, g, b) - minOf(r, g, b)
                val weight = if (sat > 45) 3L else 1L
                rSum += r * weight
                gSum += g * weight
                bSum += b * weight
                count += weight
                x += stepX
            }
            y += stepY
        }
        if (count == 0L) return Color.rgb(180, 42, 74)
        val hsv = FloatArray(3)
        Color.RGBToHSV((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt(), hsv)
        hsv[1] = hsv[1].coerceIn(0.32f, 0.72f)
        hsv[2] = hsv[2].coerceIn(0.45f, 0.78f)
        return Color.HSVToColor(hsv)
    }

    /** Crisp ZXing QR code Bitmap for Netease TV login. */
    fun generateQrBitmap(content: String, sizePx: Int = 360): Bitmap? {
        return runCatching {
            val hints = mapOf(EncodeHintType.MARGIN to 1)
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    pixels[row + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        }.getOrNull()
    }
}
