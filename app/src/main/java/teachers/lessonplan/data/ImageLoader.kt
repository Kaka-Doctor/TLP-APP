package teachers.lessonplan.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Small dependency-free image loader.
 *
 * Image references in config can be:
 *  - a bundled asset name: "opt_17955213" (bundled in assets/images as offline fallback)
 *  - an image in the GitHub images/ folder: "my_new_image" (or a replaced
 *    bundled name such as "cardmain_8151324") is loaded from
 *    https://raw.githubusercontent.com/Kaka-Doctor/TLP-APP/main/images/
 *  - a full URL: "https://example.com/images/foo.png" (cached on disk)
 *  - a built-in drawable name: "ic_home"
 *
 * The GitHub copy always wins over the copy bundled in the APK: the bundled
 * image/disk cache is shown immediately and then revalidated in the background
 * (conditional GET with ETag). That way replacing an image on GitHub with the
 * same filename updates the app without rebuilding the APK.
 */
object ImageLoader {

    private const val TAG = "TLP-Image"
    private const val REMOTE_IMAGES_BASE =
        "https://raw.githubusercontent.com/Kaka-Doctor/TLP-APP/main/images"
    private val EXTENSIONS = listOf("webp", "png", "jpg", "jpeg")

    private val mem = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    // Local disk/asset decoding never waits behind slow network calls.
    private val localExecutor = Executors.newFixedThreadPool(4)
    private val netExecutor = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    /** Keys already checked against GitHub during this process lifetime. */
    private val validated = Collections.synchronizedSet(HashSet<String>())

    /**
     * Non-zero after [invalidate]. Appended to remote image requests to bypass
     * the raw GitHub CDN cache (max-age=300) for an explicit refresh.
     */
    @Volatile
    private var cacheBust: Long = 0L

    /** Drop memory caches and re-check every image against GitHub on next load. */
    fun invalidate() {
        mem.evictAll()
        validated.clear()
        cacheBust = System.currentTimeMillis()
    }

    fun load(view: ImageView, ref: String?) {
        val key = ref?.trim().orEmpty()
        view.tag = key
        if (key.isEmpty()) {
            view.setImageDrawable(null)
            return
        }
        val isUrl = key.startsWith("http://") || key.startsWith("https://")
        val memKey = if (isUrl) "url:$key" else "asset:$key"
        mem.get(memKey)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageDrawable(null)
        val appContext = view.context.applicationContext
        localExecutor.execute {
            if (isUrl) loadUrl(appContext, view, key, memKey)
            else loadNamed(appContext, view, key, memKey)
        }
    }

    private fun loadNamed(context: Context, view: ImageView, key: String, memKey: String) {
        val generation = cacheBust
        val candidates = if (key.contains('.')) {
            listOf("images/$key")
        } else {
            EXTENSIONS.map { "images/$key.$it" }
        }

        // 1. Bundled asset in the APK (offline fallback).
        var bundled: Bitmap? = null
        var bundledPath: String? = null
        for (path in candidates) {
            val bmp = decodeAsset(context, path)
            if (bmp != null) {
                bundled = bmp
                bundledPath = path
                break
            }
        }
        if (bundled == null) {
            // Built-in drawable resource (e.g. "ic_home").
            try {
                val id = context.resources.getIdentifier(key, "drawable", context.packageName)
                if (id != 0) bundled = BitmapFactory.decodeResource(context.resources, id)
            } catch (_: Exception) {
            }
        }

        // Prefer the bundled extension first for the remote lookup (fewer 404s).
        val ordered = if (bundledPath != null) {
            listOf(bundledPath) + candidates.filter { it != bundledPath }
        } else {
            candidates
        }

        // 2. Previously downloaded GitHub copy on disk (wins over bundled).
        var diskBitmap: Bitmap? = null
        var diskUrl: String? = null
        for (path in ordered) {
            val url = remoteUrl(path)
            val cached = readDiskBitmap(context, url)
            if (cached != null) {
                diskBitmap = cached
                diskUrl = url
                break
            }
        }

        val initial = diskBitmap ?: bundled
        if (initial != null) {
            mem.put(memKey, initial)
            postBitmap(view, key, initial)
        }

        // 3. Revalidate / download the GitHub copy once per process.
        if (!validated.add(key)) return
        netExecutor.execute {
            if (cacheBust != generation) return@execute
            var start = 0
            if (diskUrl != null) {
                val idx = ordered.indexOfFirst { remoteUrl(it) == diskUrl }
                if (idx >= 0) start = idx
            }
            var fresh: Bitmap? = null
            for (i in start until ordered.size) {
                val url = remoteUrl(ordered[i])
                val res = fetchRemote(context, url)
                if (res.notModified) {
                    // 304: the disk copy (already shown as initial) is current.
                    break
                }
                if (res.bitmap != null) {
                    fresh = res.bitmap
                    break
                }
                if (res.failed) {
                    // Network error: don't try more extensions (avoids 4x timeouts).
                    break
                }
                // 404: try the next extension.
            }
            if (fresh != null && cacheBust == generation) {
                mem.put(memKey, fresh)
                if (fresh !== initial) {
                    Log.d(TAG, "remote image updated: $key")
                    postBitmap(view, key, fresh)
                }
            }
        }
    }

    private fun loadUrl(context: Context, view: ImageView, url: String, memKey: String) {
        val generation = cacheBust
        val cached = readDiskBitmap(context, url)
        if (cached != null) {
            mem.put(memKey, cached)
            postBitmap(view, url, cached)
        }
        if (!validated.add(url)) return
        netExecutor.execute {
            if (cacheBust != generation) return@execute
            val res = fetchRemote(context, url)
            val fresh = res.bitmap
            if (fresh != null && cacheBust == generation) {
                mem.put(memKey, fresh)
                if (fresh !== cached) {
                    Log.d(TAG, "remote image updated: $url")
                    postBitmap(view, url, fresh)
                }
            }
        }
    }

    private fun postBitmap(view: ImageView, tag: String, bitmap: Bitmap) {
        main.post {
            if (view.tag == tag) view.setImageBitmap(bitmap)
        }
    }

    private fun decodeAsset(context: Context, path: String): Bitmap? {
        return try {
            context.assets.open(path).use { stream -> BitmapFactory.decodeStream(stream) }
        } catch (_: Exception) {
            null
        }
    }

    private fun remoteUrl(path: String): String {
        val name = path.removePrefix("images/")
        val encoded = name.split('/').joinToString("/") {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        return "$REMOTE_IMAGES_BASE/$encoded"
    }

    private fun readDiskBitmap(context: Context, url: String): Bitmap? {
        val dir = File(context.cacheDir, "imgcache")
        val file = File(dir, sha1(url) + ".img")
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            null
        }
    }

    private data class FetchResult(
        val bitmap: Bitmap?,
        val notModified: Boolean = false,
        val failed: Boolean = false
    )

    /**
     * Downloads [url] into the disk cache. When a cached copy with an ETag
     * exists, a conditional request is sent; 304 means the cached file is
     * still current. The disk entry is always keyed by the base URL so the
     * cache-busting query parameter does not create duplicate files.
     */
    private fun fetchRemote(context: Context, url: String): FetchResult {
        val dir = File(context.cacheDir, "imgcache").apply { mkdirs() }
        val key = sha1(url)
        val file = File(dir, "$key.img")
        val etagFile = File(dir, "$key.etag")
        val hasCache = file.exists() && file.length() > 0L
        val etag = if (hasCache) {
            try {
                etagFile.takeIf { it.exists() }?.readText()?.trim().orEmpty()
            } catch (_: Exception) {
                ""
            }
        } else {
            ""
        }
        val requestUrl = if (cacheBust > 0L) {
            val sep = if (url.contains("?")) "&" else "?"
            url + sep + "v=" + cacheBust
        } else {
            url
        }
        var connection: HttpURLConnection? = null
        try {
            connection = URL(requestUrl).openConnection() as HttpURLConnection
            connection.connectTimeout = 8000
            connection.readTimeout = 12000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "TLP-Android")
            connection.setRequestProperty("Cache-Control", "no-cache")
            if (etag.isNotEmpty()) connection.setRequestProperty("If-None-Match", etag)
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED && hasCache) {
                return FetchResult(null, notModified = true)
            }
            if (code != HttpURLConnection.HTTP_OK) {
                // 404 for one extension is normal; 5xx/timeouts are failures.
                return FetchResult(null, failed = code !in 400..499)
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return FetchResult(null, failed = true)
            val responseEtag = connection.getHeaderField("ETag")
            try {
                FileOutputStream(file).use { it.write(bytes) }
                if (!responseEtag.isNullOrBlank()) etagFile.writeText(responseEtag)
                else if (etagFile.exists()) etagFile.delete()
            } catch (_: Exception) {
            }
            return FetchResult(decodeSampled(bytes, 1200))
        } catch (_: Exception) {
            return FetchResult(null, failed = true)
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Exception) {
            }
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
