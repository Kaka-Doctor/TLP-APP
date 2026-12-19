package teachers.lessonplan.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import teachers.lessonplan.R

const val PLAY_STORE_URL =
    "https://play.google.com/store/apps/details?id=teachers.lessonplan"
const val PLAY_RATE_URL =
    "https://play.google.com/store/apps/details?id=teachers.lessonplan&showAllReviews=true"

/**
 * Known social/communication apps. When a link points at one of these
 * services the installed app is opened first (Instagram, Facebook, WhatsApp,
 * Telegram, TikTok, X/Twitter, YouTube) and the browser is only a fallback.
 */
private val APP_BY_HOST = mapOf(
    "instagram.com" to "com.instagram.android",
    "facebook.com" to "com.facebook.katana",
    "fb.com" to "com.facebook.katana",
    "fb.me" to "com.facebook.katana",
    "tiktok.com" to "com.zhiliaoapp.musically",
    "wa.me" to "com.whatsapp",
    "whatsapp.com" to "com.whatsapp",
    "t.me" to "org.telegram.messenger",
    "telegram.me" to "org.telegram.messenger",
    "twitter.com" to "com.twitter.android",
    "x.com" to "com.twitter.android",
    "youtube.com" to "com.google.android.youtube",
    "youtu.be" to "com.google.android.youtube"
)

/** Deep-link schemes used by those apps (instagram://, fb://, whatsapp://, ...). */
private val APP_BY_SCHEME = mapOf(
    "instagram" to "com.instagram.android",
    "fb" to "com.facebook.katana",
    "whatsapp" to "com.whatsapp",
    "tg" to "org.telegram.messenger",
    "twitter" to "com.twitter.android",
    "tiktok" to "com.zhiliaoapp.musically",
    "youtube" to "com.google.android.youtube",
    "vnd.youtube" to "com.google.android.youtube"
)

/** Web page used when a social deep link cannot be handled by its app. */
private val WEB_FALLBACK_BY_SCHEME = mapOf(
    "instagram" to "https://www.instagram.com/",
    "fb" to "https://www.facebook.com/",
    "whatsapp" to "https://wa.me/",
    "tg" to "https://t.me/",
    "twitter" to "https://x.com/",
    "tiktok" to "https://www.tiktok.com/",
    "youtube" to "https://www.youtube.com/",
    "vnd.youtube" to "https://www.youtube.com/"
)

private fun hostMatches(host: String, domain: String): Boolean =
    host == domain || host.endsWith(".$domain")

private fun appForHost(host: String?): String? {
    val h = host?.lowercase().orEmpty()
    if (h.isEmpty()) return null
    for ((domain, pkg) in APP_BY_HOST) {
        if (hostMatches(h, domain)) return pkg
    }
    return null
}

private fun startExternal(context: Context, intent: Intent): Boolean = try {
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
    true
} catch (_: Exception) {
    false
}

private fun startInApp(context: Context, uri: Uri, pkg: String): Boolean =
    startExternal(context, Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))

/**
 * Opens an `intent://...#Intent;...;end` link. These are used by web pages
 * (for example Instagram's "Open Instagram" button). Passing the raw string to
 * ACTION_VIEW does not work and shows "No app can open this link", so the
 * intent URI must be parsed first.
 */
private fun openIntentUri(context: Context, raw: String): Boolean {
    val parsed = try {
        Intent.parseUri(raw, Intent.URI_INTENT_SCHEME)
    } catch (_: Exception) {
        null
    }
    if (parsed == null) {
        Toast.makeText(context, R.string.web_no_app, Toast.LENGTH_SHORT).show()
        return true
    }
    parsed.addCategory(Intent.CATEGORY_BROWSABLE)
    parsed.component = null
    if (startExternal(context, parsed)) return true

    // The page can tell us where to go when the app is missing.
    val fallbackUrl = parsed.getStringExtra("browser_fallback_url")
    if (!fallbackUrl.isNullOrBlank()) {
        openUrl(context, fallbackUrl)
        return true
    }
    val pkg = parsed.`package`
    if (!pkg.isNullOrBlank()) {
        if (startInApp(
                context,
                Uri.parse("market://details?id=$pkg"),
                "com.android.vending"
            )
        ) return true
        if (startExternal(
                context,
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
            )
        ) return true
    }
    Toast.makeText(context, R.string.web_no_app, Toast.LENGTH_SHORT).show()
    return true
}

/** Opens a URL in the matching app when possible, otherwise in a browser. */
fun openUrl(context: Context, url: String?) {
    val raw = url?.trim().orEmpty()
    if (raw.isEmpty()) return
    if (raw.startsWith("intent:", ignoreCase = true)) {
        openIntentUri(context, raw)
        return
    }
    val uri = try {
        Uri.parse(raw)
    } catch (_: Exception) {
        Toast.makeText(context, R.string.open_failed, Toast.LENGTH_SHORT).show()
        return
    }
    val scheme = uri.scheme?.lowercase().orEmpty()

    if (scheme == "http" || scheme == "https") {
        // Open the installed social app (Instagram, Facebook, WhatsApp, ...)
        // when the link belongs to one; fall back to a browser below.
        val pkg = appForHost(uri.host)
        if (pkg != null && startInApp(context, uri, pkg)) return
        val host = uri.host?.lowercase().orEmpty()
        if (hostMatches(host, "youtube.com") || host == "youtu.be") {
            if (startExternal(context, Intent(Intent.ACTION_VIEW, uri))) return
        }
        try {
            val customTabs = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setUrlBarHidingEnabled(true)
                .build()
            customTabs.launchUrl(context, uri)
            return
        } catch (_: Exception) {
            // Fall through to ACTION_VIEW.
        }
        if (startExternal(context, Intent(Intent.ACTION_VIEW, uri))) return
        Toast.makeText(context, R.string.open_failed, Toast.LENGTH_SHORT).show()
        return
    }

    // Custom app scheme such as instagram://, fb://, whatsapp:// or tg://.
    val schemePkg = APP_BY_SCHEME[scheme]
    if (schemePkg != null) {
        if (startExternal(context, Intent(Intent.ACTION_VIEW, uri))) return
        val web = WEB_FALLBACK_BY_SCHEME[scheme]?.let { Uri.parse(it) }
        if (web != null && startInApp(context, web, schemePkg)) return
        if (web != null) {
            openUrl(context, web.toString())
            return
        }
        Toast.makeText(context, R.string.web_no_app, Toast.LENGTH_SHORT).show()
        return
    }

    if (startExternal(context, Intent(Intent.ACTION_VIEW, uri))) return
    Toast.makeText(context, R.string.open_failed, Toast.LENGTH_SHORT).show()
}

fun shareText(context: Context, subject: String, text: String, chooserTitle: String) {
    try {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    } catch (_: Exception) {
        Toast.makeText(context, R.string.share_failed, Toast.LENGTH_SHORT).show()
    }
}

fun openPlayStore(context: Context, url: String) {
    val webUri = Uri.parse(url)
    val marketUri = if (webUri.host == "play.google.com") {
        webUri.getQueryParameter("id")?.let { id ->
            val reviews =
                if (webUri.getQueryParameter("showAllReviews") != null) "&showAllReviews=true" else ""
            Uri.parse("market://details?id=$id$reviews")
        }
    } else {
        null
    }

    val attempts = ArrayList<Intent>()
    if (marketUri != null) {
        attempts.add(Intent(Intent.ACTION_VIEW, marketUri).setPackage("com.android.vending"))
        attempts.add(Intent(Intent.ACTION_VIEW, marketUri))
    }
    attempts.add(Intent(Intent.ACTION_VIEW, webUri))

    for (intent in attempts) {
        try {
            context.startActivity(intent)
            return
        } catch (_: Exception) {
            // Try the next option: store app, then the web listing.
        }
    }
    Toast.makeText(context, R.string.rate_failed, Toast.LENGTH_SHORT).show()
}

fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()
