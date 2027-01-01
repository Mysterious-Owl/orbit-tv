package dev.orbit.launcher

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/** Full-screen photo viewer. Left/Right = previous/next photo, Back = close. */
class ViewerActivity : Activity() {
    private lateinit var image: ImageView
    private lateinit var caption: TextView
    private var list: List<String> = emptyList()
    private var index = 0
    private var current: Bitmap? = null
    private val decoder = Executors.newSingleThreadExecutor()   // one at a time: two big photos could fill the memory
    @Volatile private var turn = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: return finish()
        list = intent.getStringArrayExtra("list")?.toList()?.takeIf { path in it } ?: listOf(path)
        index = list.indexOf(path).coerceAtLeast(0)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        caption = TextView(this).apply {
            setTextColor(0xCCFFFFFF.toInt()); textSize = 13f
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            setPadding(24, 12, 24, 12)
        }
        root.addView(image)
        root.addView(caption, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        setContentView(root)
        load()
    }

    private fun load() {
        val f = File(list[index])
        caption.text = "${f.name}   ${index + 1} / ${list.size}"
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val mine = ++turn
        decoder.execute {
            if (mine != turn) return@execute   // already on to the next photo
            val b = decode(f, w, h)
            runOnUiThread {
                if (isDestroyed || mine != turn) { b?.recycle(); return@runOnUiThread }
                image.setImageBitmap(b)
                current?.recycle()
                current = b
            }
        }
    }

    /** Decodes no bigger than the screen (keeps memory low) and applies the photo's rotation. */
    private fun decode(f: File, w: Int, h: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= w || o.outHeight / (s * 2) >= h) s *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
        val deg = when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (b != null && deg != 0f) {
            Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg) }, true)
                .also { if (it !== b) b.recycle() }
        } else b
    } catch (_: Throwable) { null }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT ->
                if (index < list.size - 1) { index++; load() }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS ->
                if (index > 0) { index--; load() }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onDestroy() {
        turn++
        decoder.shutdown()
        image.setImageDrawable(null)
        current?.recycle()
        super.onDestroy()
    }
}
