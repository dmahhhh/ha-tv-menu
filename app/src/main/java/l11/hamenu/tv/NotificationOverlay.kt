package l11.hamenu.tv

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.content.res.ColorStateList
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** Non-focusable transient notification: doesn't interrupt remote navigation or playback by default. */
class NotificationOverlay(private val ctx: Context, private val windowType: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var root: View? = null
    private var imageCall: Call? = null
    private var tone: ToneGenerator? = null
    private var pausedByUs = false
    private var progress: ProgressBar? = null
    private var startMs = 0L
    private var durationMs = 0L
    private fun dp(value: Int) = (value * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun show(request: NotificationRequest) {
        val inheritedPause = hide(resume = !request.pause)
        pausedByUs = if (request.pause) inheritedPause || audio.isMusicActive else false
        if (request.pause && pausedByUs && !inheritedPause) media(KeyEvent.KEYCODE_MEDIA_PAUSE)
        val accent = Color.parseColor(request.color)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            background = GradientDrawable().apply { setColor(Color.rgb(25, 30, 40)); cornerRadius = dp(15).toFloat(); setStroke(dp(1), Color.rgb(65, 75, 90)) }
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(UiIcon(ctx, request.icon, accent), LinearLayout.LayoutParams(dp(35), dp(35)).apply { marginEnd = dp(12) })
        val copy = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(TextView(ctx).apply { text = request.title; textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        if (request.message.isNotBlank()) copy.addView(TextView(ctx).apply { text = request.message; textSize = 16f; setTextColor(Color.rgb(210, 218, 228)); maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(5), 0, 0) })
        row.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)
        val image = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        card.addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(154)).apply { topMargin = dp(10) })
        progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; this.progress = 1000; progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(55,255,255,255))
        }
        card.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(14) })
        val screenW = ctx.resources.displayMetrics.widthPixels
        val params = WindowManager.LayoutParams(minOf(dp(390), screenW - dp(48)).coerceAtLeast(dp(160)),
            ViewGroup.LayoutParams.WRAP_CONTENT, windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = when (request.position) {
                "top_left" -> Gravity.TOP or Gravity.LEFT
                "bottom_right" -> Gravity.BOTTOM or Gravity.RIGHT
                "bottom_left" -> Gravity.BOTTOM or Gravity.LEFT
                "center" -> Gravity.CENTER
                else -> Gravity.TOP or Gravity.RIGHT
            }
            x = if (request.position == "center") 0 else dp(24); y = if (request.position == "center") 0 else dp(24)
        }
        try { wm.addView(card, params); root = card } catch (e: Exception) {
            Log.w(TAG, "Could not display notification", e); hide(); return
        }
        durationMs = request.duration * 1000L; startMs = SystemClock.elapsedRealtime()
        main.post(tick)
        request.imageUrl?.let { fetchImage(it, card, image) }
        if (request.sound) runCatching {
            val generator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
            tone = generator; generator.startTone(ToneGenerator.TONE_PROP_BEEP, 220)
            main.postDelayed({ if (tone === generator) { generator.release(); tone = null } }, 350)
        }
    }

    /** Returns pause ownership so a higher-priority doorbell can take it over. */
    fun hide(resume: Boolean = true): Boolean {
        val old = root; root = null
        main.removeCallbacks(tick)
        imageCall?.cancel(); imageCall = null
        tone?.release(); tone = null
        if (old != null) runCatching { wm.removeViewImmediate(old) }
        progress = null
        val wasPaused = pausedByUs; pausedByUs = false
        if (wasPaused && resume) media(KeyEvent.KEYCODE_MEDIA_PLAY)
        return wasPaused
    }

    private val tick = object : Runnable {
        override fun run() {
            if (root == null) return
            val remaining = durationMs - (SystemClock.elapsedRealtime() - startMs)
            if (remaining <= 0) { hide(); return }
            progress?.progress = (remaining * 1000 / durationMs).toInt()
            main.postDelayed(this, 100)
        }
    }

    private fun fetchImage(url: String, expected: View, image: ImageView) {
        val request = runCatching { Request.Builder().url(url).build() }.getOrNull() ?: return
        val call = HTTP.newCall(request); imageCall = call
        Thread({
            runCatching {
                call.execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val body = r.body ?: return@use
                    if (body.contentLength() > MAX_IMAGE) return@use
                    val stream = body.byteStream(); val bytes = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                    while (true) { val n = stream.read(buffer); if (n < 0) break; if (bytes.size() + n > MAX_IMAGE) return@use; bytes.write(buffer, 0, n) }
                    val data = bytes.toByteArray(); val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@use
                    var sample = 1; while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 720) sample *= 2
                    val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@use
                    main.post { if (root === expected) { image.setImageBitmap(bitmap); image.visibility = View.VISIBLE } else bitmap.recycle() }
                }
            }.onFailure { if (!call.isCanceled()) Log.w(TAG, "Notification image unavailable") }
        }, "notification-image").apply { isDaemon = true; start() }
    }

    private fun media(code: Int) = runCatching {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
    companion object {
        private const val TAG = "HAMenu"
        private const val MAX_IMAGE = 2 * 1024 * 1024
        private val HTTP = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
    }
}
