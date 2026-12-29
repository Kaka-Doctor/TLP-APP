package teachers.lessonplan.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import teachers.lessonplan.BuildConfig
import teachers.lessonplan.ads.AdsManager
import java.net.HttpURLConnection
import java.net.URL

/**
 * Holds the app's content model.
 *
 * Content is driven by a single JSON file. The copy bundled in assets is
 * always available offline; a newer copy is fetched from the public GitHub
 * repo (BuildConfig.CONFIG_URL_GITHUB, the canonical source) and cached
 * locally. Netlify (BuildConfig.CONFIG_URL) is only a fallback because a
 * stale Netlify deploy must never hide edits made on GitHub.
 * That lets the owner change the home screen, icons, sections, links and the
 * bottom menu by editing config/app_config.json on GitHub - no rebuild needed.
 */
object ConfigRepository {

    const val RESULT_OFFLINE = 0
    const val RESULT_UPTODATE = 1
    const val RESULT_UPDATED = 2
    const val RESULT_ERROR = 3

    private const val ASSET_CONFIG = "config/app_config.json"
    private const val PREFS = "remote_content"
    private const val KEY_CACHE = "config_json"
    private const val KEY_FETCHED = "fetched_at"
    private const val MIN_REFRESH_MS = 60_000L

    @Volatile
    private var cached: JSONObject? = null

    fun config(context: Context): JSONObject {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val loaded = load(context.applicationContext)
            cached = loaded
            return loaded
        }
    }

    fun section(context: Context, id: String?): JSONObject? {
        if (id.isNullOrBlank()) return null
        return config(context).optJSONObject("sections")?.optJSONObject(id)
    }

    fun bottomMenu(context: Context): List<JSONObject> {
        val array = config(context).optJSONArray("bottomMenu") ?: return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { out.add(it) }
        }
        return out
    }

    fun homeSectionId(context: Context): String =
        config(context).optString("home", "home_free")

    private fun load(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val remote = prefs.getString(KEY_CACHE, null)
        if (remote != null) {
            parse(remote)?.let { return it }
        }
        return try {
            val bundled = context.assets.open(ASSET_CONFIG)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            parse(bundled) ?: JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun parse(text: String): JSONObject? {
        return try {
            val obj = JSONObject(text)
            val sections = obj.optJSONObject("sections")
            val menu = obj.optJSONArray("bottomMenu")
            if (sections != null && sections.length() > 0 && menu != null) obj else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fetches the remote config in the background. [callback] runs on the main
     * thread with one of the RESULT_* values.
     */
    fun refreshAsync(
        context: Context,
        force: Boolean = false,
        callback: ((Int) -> Unit)? = null
    ) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_FETCHED, 0L)
        if (!force && now - last < MIN_REFRESH_MS) {
            callback?.invoke(RESULT_UPTODATE)
            return
        }
        if (!AdsManager.isOnline(app)) {
            callback?.invoke(RESULT_OFFLINE)
            return
        }

        Thread {
            var result = RESULT_ERROR
            var delivered = false
            // GitHub raw first: edits made directly on GitHub are canonical.
            // Netlify is only a fallback in case raw GitHub is unreachable.
            val sources = listOf(BuildConfig.CONFIG_URL_GITHUB, BuildConfig.CONFIG_URL)
            for (source in sources) {
                var connection: HttpURLConnection? = null
                try {
                    val sep = if (source.contains("?")) "&" else "?"
                    val url = source + sep + "ts=" + System.currentTimeMillis()
                    connection = URL(url).openConnection() as HttpURLConnection
                    connection.connectTimeout = 8000
                    connection.readTimeout = 8000
                    connection.requestMethod = "GET"
                    connection.instanceFollowRedirects = true
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("Cache-Control", "no-cache")
                    connection.setRequestProperty(
                        "User-Agent",
                        "TLP-Android/${BuildConfig.VERSION_NAME}"
                    )
                    try {
                        if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                            val text = connection.inputStream
                                .bufferedReader(Charsets.UTF_8).use { it.readText() }
                            val parsed = parse(text)
                            if (parsed != null) {
                                val current = config(app).toString()
                                val incoming = parsed.toString()
                                prefs.edit()
                                    .putString(KEY_CACHE, text)
                                    .putLong(KEY_FETCHED, System.currentTimeMillis())
                                    .apply()
                                cached = parsed
                                result = if (incoming != current) RESULT_UPDATED else RESULT_UPTODATE
                                delivered = true
                                Log.d("TLP-Config", "fetched from $source updated=${incoming != current}")
                            }
                        }
                    } finally {
                        connection.disconnect()
                    }
                    if (delivered) break
                } catch (e: Exception) {
                    try {
                        connection?.disconnect()
                    } catch (_: Exception) {
                    }
                    Log.w("TLP-Config", "source failed: $source (${e.message})")
                    // Try the next source (GitHub raw -> Netlify fallback).
                }
            }
            if (!delivered) {
                // Offline or no reachable source: bundled/cached content stays.
                result = if (AdsManager.isOnline(app)) RESULT_ERROR else RESULT_OFFLINE
            }
            Handler(Looper.getMainLooper()).post {
                callback?.invoke(result)
            }
        }.start()
    }
}
