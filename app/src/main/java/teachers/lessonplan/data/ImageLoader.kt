package teachers.lessonplan.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Small dependency-free image loader.
 *
 * Image references in config can be:
 *  - a bundled asset name: "opt_17955213" (resolved from assets/images)
 *  - a new image name added to the GitHub images/ folder:
 *    "my_new_image" is loaded from
 *    https://raw.githubusercontent.com/Kaka-Doctor/TLP-APP/main/images/
 *    when it is not bundled in the APK
 *  - a full URL: "https://example.com/images/foo.png" (cached on disk)
 *  - a built-in drawable name: "ic_home"
 */
object ImageLoader {

    private const val REMOTE_IMAGES_BASE =
        "https://raw.githubusercontent.com/Kaka-Doctor/TLP-APP/main/images"

    private val mem = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val executor = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    fun load(view: ImageView, ref: String?) {
        val key = ref?.trim().orEmpty()
        view.tag = key
        if (key.isEmpty()) {
            view.setImageDrawable(null)
            return
        }
        val memKey = if (key.startsWith("http://") || key.startsWith("https://")) {
            "url:$key"
        } else {
            "asset:$key"
        }
        mem.get(memKey)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageDrawable(null)
        val appContext = view.context.applicationContext
        executor.execute {
            val bitmap = try {
                if (memKey.startsWith("url:")) loadRemote(appContext, key) else loadBundled(appContext, key)
            } catch (_: Exception) {
                null
            }
            if (bitmap != null) mem.put(memKey, bitmap)
            main.post {
                if (view.tag == key) {
                    if (bitmap != null) view.setImageBitmap(bitmap) else view.setImageDrawable(null)
                }
            }
        }
    }

    private fun loadBundled(context: Context, key: String): Bitmap? {
        // Bundled asset image
        val candidates = if (key.contains('.')) {
            listOf("images/$key")
        } else {
            listOf(
                "images/$key.webp",
                "images/$key.png",
                "images/$key.jpg",
                "images/$key.jpeg"
            )
        }
        for (path in candidates) {
            try {
                context.assets.open(path).use { stream ->
                    return BitmapFactory.decodeStream(stream)
                }
            } catch (_: Exception) {
                // Try next extension.
            }
        }
        // Built-in drawable resource (e.g. "ic_home")
        try {
            val id = context.resources.getIdentifier(key, "drawable", context.packageName)
            if (id != 0) return BitmapFactory.decodeResource(context.resources, id)
        } catch (_: Exception) {
            // Fall through to remote lookup.
        }
        // Not bundled in the APK: try the images/ folder on GitHub so a new
        // image can be added from GitHub without rebuilding the app.
        for (path in candidates) {
            try {
                val name = path.removePrefix("images/")
                val encoded = name.split('/').joinToString("/") {
                    java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                }
                loadRemote(context, "$REMOTE_IMAGES_BASE/$encoded")?.let { return it }
            } catch (_: Exception) {
                // Try the next extension / give up (icon stays empty).
            }
        }
        return null
    }

    private fun loadRemote(context: Context, url: String): Bitmap? {
        val dir = File(context.cacheDir, "imgcache").apply { mkdirs() }
        val file = File(dir, sha1(url) + ".img")
        if (file.exists() && file.length() > 0) {
            BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 12000
        connection.readTimeout = 12000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "TLP-Android")
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val bytes = connection.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return null
            try {
                FileOutputStream(file).use { it.write(bytes) }
            } catch (_: Exception) {
            }
            return decodeSampled(bytes, 1200)
        } finally {
            connection.disconnect()
        }
    }

    private fun decodeSampled(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun sha1(text: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
