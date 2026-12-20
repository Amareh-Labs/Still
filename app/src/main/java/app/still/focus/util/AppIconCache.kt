package app.still.focus.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache

object AppIconCache {
    private val cache = object : LruCache<String, Drawable>(160) {}

    fun getIcon(context: Context, packageName: String): Drawable? {
        cache.get(packageName)?.let { return it }
        val loaded = runCatching {
            context.packageManager.getApplicationIcon(packageName)
        }.getOrNull() ?: return null
        // Scale down oversized icons to crisp 128px bitmaps so lists stay ultra-smooth
        val drawable = try {
            if (loaded is BitmapDrawable && loaded.bitmap != null && loaded.bitmap.width <= 192) {
                loaded
            } else {
                val size = 128
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                loaded.setBounds(0, 0, size, size)
                loaded.draw(canvas)
                BitmapDrawable(context.resources, bmp)
            }
        } catch (_: Exception) {
            loaded
        }
        cache.put(packageName, drawable)
        return drawable
    }

    fun clear() = cache.evictAll()
}
