package l11.hamenu.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Consumes Frigate's native multipart JPEG feed, entirely outside the video/WebView stack. */
class MjpegView(context: Context, baseUrl: String, camera: String, private val haToken: String? = null) : FrameLayout(context) {
    private val url = baseUrl.trim().trimEnd('/').toHttpUrlOrNull()?.newBuilder()
        ?.addPathSegment("api")?.apply {
            if (haToken != null) addPathSegment("camera_proxy_stream")
            addPathSegment(camera.trim())
            if (haToken == null) { addQueryParameter("fps", "5"); addQueryParameter("height", "360") }
        }?.build()
        ?.takeIf { camera.isNotBlank() }
    private val main = Handler(Looper.getMainLooper())
    private val image = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.BLACK)
        isFocusable = false
    }
    private val status = TextView(context).apply {
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        textSize = 16f
        text = "MJPEG …"
        isFocusable = false
    }
    private val running = AtomicBoolean(false)
    private val queued = AtomicBoolean(false)
    @Volatile private var call: Call? = null
    @Volatile private var worker: Thread? = null
    private var displayed: Bitmap? = null

    init {
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun start() {
        val target = url ?: run { status.text = "Camera URL / name missing"; return }
        if (!running.compareAndSet(false, true)) return
        worker = Thread({
            while (running.get()) {
                try {
                    val request = Request.Builder().url(target).header("Accept", "multipart/x-mixed-replace").apply {
                        if (haToken != null) header("Authorization", "Bearer $haToken")
                    }.build()
                    val current = CLIENT.newCall(request)
                    call = current
                    if (!running.get()) { current.cancel(); break }
                    current.execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Empty response")
                        if (!body.contentType().toString().startsWith("multipart/", ignoreCase = true))
                            throw IOException("Not an MJPEG feed")
                        Log.i(TAG, "MJPEG connected")
                        BufferedInputStream(body.byteStream()).use { input ->
                            while (running.get()) {
                                val jpeg = readJpeg(input) ?: throw IOException("MJPEG stream ended")
                                if (!queued.compareAndSet(false, true)) continue
                                val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                                if (bitmap == null) { queued.set(false); continue }
                                main.post {
                                    try {
                                        if (running.get()) {
                                            displayed = bitmap
                                            image.setImageBitmap(bitmap)
                                            status.visibility = GONE
                                            // Previous frame becomes unreachable; allow GC to reclaim it.
                                        } else bitmap.recycle()
                                    } finally { queued.set(false) }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!running.get()) break
                    Log.w(TAG, "MJPEG request failed: ${e.javaClass.simpleName}")
                    main.post { if (running.get()) { status.text = "MJPEG: ${if (e is IOException && e.message?.startsWith("HTTP ") == true) e.message else "connection interrupted"}"; status.visibility = VISIBLE } }
                    if (e.message == "HTTP 401" || e.message == "HTTP 403") break
                    try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
                } finally { call = null }
            }
        }, "frigate-mjpeg").apply { isDaemon = true; start() }
    }

    fun stop() {
        running.set(false)
        call?.cancel()
        worker?.interrupt()
        worker = null
        image.setImageDrawable(null)
        displayed = null
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    companion object {
        private const val TAG = "HAMenu"
        private const val MAX_FRAME = 4 * 1024 * 1024
        private val CLIENT = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS).build()

        /** Frigate sends standard JPEG start/end markers in each multipart body. */
        internal fun readJpeg(input: InputStream): ByteArray? {
            var previous = -1
            var skipped = 0
            while (true) {
                val next = input.read()
                if (next < 0) return null
                if (previous == 0xff && next == 0xd8) break
                previous = next
                if (++skipped > MAX_FRAME) throw IOException("JPEG marker not found")
            }
            val bytes = ByteArrayOutputStream(32 * 1024)
            bytes.write(0xff); bytes.write(0xd8)
            previous = 0xd8
            while (bytes.size() < MAX_FRAME) {
                val next = input.read()
                if (next < 0) return null
                bytes.write(next)
                if (previous == 0xff && next == 0xd9) return bytes.toByteArray()
                previous = next
            }
            throw IOException("JPEG frame too large")
        }
    }
}
