package teachers.lessonplan.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.URLUtil
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import org.json.JSONObject
import teachers.lessonplan.BuildConfig
import teachers.lessonplan.R
import teachers.lessonplan.ads.AdsManager
import teachers.lessonplan.databinding.ActivityLocalHtmlBinding
import teachers.lessonplan.util.AppSettings
import teachers.lessonplan.util.openUrl
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-app browser used for:
 *  - options marked popup=1 (lesson plan generators, buy / download pages)
 *  - AppCreator HTML sections (teacher tools, notices, YouTube embed, ...)
 *
 * It also supports saving files (data:, blob: and http/https downloads) and
 * turns window.print() into Android's print/PDF dialog so "Download As PDF"
 * works inside the lesson plan pages.
 */
class LocalHtmlActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLocalHtmlBinding
    private val printContainers = ArrayList<FrameLayout>()
    private var lastFailedUrl: String? = null
    private var showingOffline = false
    private var pendingLegacySave: PendingSave? = null

    private data class PendingSave(val name: String, val mime: String, val bytes: ByteArray)

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (showingOffline) {
                finish()
                return
            }
            val web = binding.webView
            if (web.canGoBack()) web.goBack() else finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSettings.applyTheme(this)

        binding = ActivityLocalHtmlBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        AppSettings.applyBarAppearance(this)
        applyInsets()
        // The strip under the WebView / banner (the phone's navigation-bar
        // area) uses the same colour as the bottom menu in MainActivity.
        binding.root.setBackgroundColor(AppSettings.color(this, R.attr.bottomNavBg))

        val start = AppSettings.color(this, R.attr.ribbonStart)
        val end = AppSettings.color(this, R.attr.ribbonEnd)
        binding.htmlRibbon.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(start, end)
        )
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        binding.htmlTitle.text = title.ifBlank { getString(R.string.app_title) }
        binding.btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        onBackPressedDispatcher.addCallback(this, backCallback)

        setupWebView()

        val htmlFile = intent.getStringExtra(EXTRA_HTML_FILE)
        val url = intent.getStringExtra(EXTRA_URL)
        when {
            !htmlFile.isNullOrBlank() -> {
                val safeFile = htmlFile.replace("..", "").trimStart('/')
                val html = runCatching {
                    assets.open("html/$safeFile").bufferedReader().use { it.readText() }
                }.getOrNull()
                if (html != null && (html.contains("youtube.com/embed") || html.contains("youtube-nocookie.com/embed"))) {
                    // YouTube embeds reject file:// (and self-referential
                    // youtube.com) origins with Error 152/153; load with an
                    // https app-origin base so the iframe gets a valid referer.
                    binding.webView.loadDataWithBaseURL(
                        "https://appassets.androidplatform.net/", html, "text/html", "utf-8", null
                    )
                } else {
                    binding.webView.loadUrl("file:///android_asset/html/$safeFile")
                }
            }
            !url.isNullOrBlank() -> {
                lastFailedUrl = url
                val remote = url.startsWith("http://", true) || url.startsWith("https://", true)
                if (remote && !AdsManager.isOnline(this)) {
                    // Show the friendly offline screen straight away instead
                    // of the browser's error page with the raw link in it.
                    showOfflinePage(url)
                } else {
                    binding.webView.loadUrl(url)
                }
            }
            else -> finish()
        }
        AppSettings.applyFonts(binding.htmlTitle)

        binding.root.post {
            if (isFinishing || isDestroyed) return@post
            AdsManager.initialize(application)
            AdsManager.loadBanner(this, binding.bannerContainer)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            AdsManager.initialize(application)
            AdsManager.loadBanner(this, binding.bannerContainer)
        }
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            // Keep the WebView and the banner above the phone's navigation bar
            // so the banner is never covered by it.
            binding.root.setPadding(bars.left, 0, bars.right, bars.bottom)
            binding.htmlRibbon.updatePadding(top = bars.top)
            insets
        }
    }

    private fun setupWebView() {
        val web = binding.webView
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        val settings = web.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(false)
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

        web.addJavascriptInterface(WebBridge(), "TLPAndroid")

        web.webChromeClient = WebChromeClient()

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme == "http" || scheme == "https" || scheme == "file" ||
                    scheme == "about" || scheme == "javascript" || scheme == "data"
                ) {
                    return false
                }
                // App deep links (intent://, instagram://, fb://, whatsapp://,
                // mailto:, tel:, ...) are opened by the app that can handle
                // them, with a browser fallback.
                openUrl(this@LocalHtmlActivity, uri.toString())
                return true
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url.isNullOrBlank()) return false
                val scheme = try {
                    Uri.parse(url).scheme?.lowercase().orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (scheme == "http" || scheme == "https" || scheme == "file" ||
                    scheme == "about" || scheme == "javascript" || scheme == "data"
                ) {
                    return false
                }
                openUrl(this@LocalHtmlActivity, url)
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                Log.d(TAG, "onPageStarted: $url")
                val started = url.orEmpty()
                if (!isLocalAssetUrl(started)) {
                    showingOffline = false
                    if (started.startsWith("http://", true) || started.startsWith("https://", true)) {
                        lastFailedUrl = started
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                Log.w(TAG, "onReceivedError: main=${request?.isForMainFrame} url=${request?.url} code=${error?.errorCode}")
                if (request == null || !request.isForMainFrame) return
                val uri = request.url ?: return
                val scheme = uri.scheme?.lowercase().orEmpty()
                // Only network pages: never replace local assets with the
                // offline screen.
                if (scheme != "http" && scheme != "https") return
                showOfflinePage(uri.toString())
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                Log.d(TAG, "onPageFinished: $url")
                if (url != null && url.endsWith("/offline.html")) return
                injectPrintHook()
            }
        }

        web.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            handleDownload(url, userAgent, contentDisposition, mimetype)
        })
    }

    // ------------------------------------------------------------------
    // offline screen (hides the raw URL error page)
    // ------------------------------------------------------------------

    private fun isLocalAssetUrl(url: String?): Boolean {
        val u = url.orEmpty()
        return u.startsWith("https://appassets.androidplatform.net/") ||
            u.startsWith("file:///android_asset/")
    }

    private fun showOfflinePage(failedUrl: String?) {
        if (isFinishing || isDestroyed) return
        if (!failedUrl.isNullOrBlank()) lastFailedUrl = failedUrl
        if (showingOffline) return
        showingOffline = true
        Log.d(TAG, "showOfflinePage for $failedUrl")
        val html = try {
            assets.open("html/offline.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        }
        Log.d(TAG, "offline html length: ${html?.length ?: -1}")
        val page = html ?: (
            "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
                "<style>body{font-family:sans-serif;padding:40px 24px;text-align:center;color:#22313f}" +
                "h2{color:#1b6fa8}button{padding:12px 26px;border:0;border-radius:24px;background:#2d9cdb;color:#fff;font-size:16px}</style>" +
                "</head><body><h2>Hakuna Mtandao / No Internet Connection</h2>" +
                "<p>Tafadhali washa Wi-Fi au data ya simu kisha ujaribu tena.</p>" +
                "<button onclick=\"TLPAndroid.retry()\">Jaribu Tena / Try Again</button></body></html>"
            )
        binding.webView.stopLoading()
        binding.webView.loadDataWithBaseURL(
            "https://appassets.androidplatform.net/offline.html",
            page,
            "text/html",
            "utf-8",
            null
        )
    }

    /** Called by the "Try Again" button on the offline screen. */
    @JavascriptInterface
    fun retry() {
        Log.d(TAG, "retry() called")
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            Log.d(TAG, "retry(): online=${AdsManager.isOnline(this)} lastUrl=$lastFailedUrl")
            if (!AdsManager.isOnline(this)) {
                Toast.makeText(this, R.string.offline_still, Toast.LENGTH_SHORT).show()
                return@runOnUiThread
            }
            val target = lastFailedUrl
            if (target.isNullOrBlank()) {
                finish()
                return@runOnUiThread
            }
            showingOffline = false
            binding.webView.loadUrl(target)
        }
    }

    private fun injectPrintHook() {
        // The lesson plan generator lives in a same-origin iframe, so hook
        // window.print and data:/blob: download links in this document and in
        // every accessible frame. Frames get stable ids (f0 = top, f1 = first
        // iframe, ...) so printing can target the frame that asked for it.
        val js = """
            (function(){
              function bridge(){
                try { if (window.top && window.top !== window && window.top.TLPAndroid) return window.top.TLPAndroid; } catch(e){}
                try { if (TLPAndroid) return TLPAndroid; } catch(e){}
                return null;
              }
              function frames(){
                var list = [window];
                function walk(doc){
                  var fs = doc.querySelectorAll('iframe,frame');
                  for (var i=0;i<fs.length;i++){
                    try{
                      var cw = fs[i].contentWindow;
                      if (cw && cw.document){ list.push(cw); walk(cw.document); }
                    }catch(e){}
                  }
                }
                try{ walk(document); }catch(e){}
                return list;
              }
              function hookAnchor(w){
                try{
                  if(!w || !w.HTMLAnchorElement || !w.HTMLAnchorElement.prototype) return;
                  var proto = w.HTMLAnchorElement.prototype;
                  if(proto.__tlpAnchorHooked) return;
                  proto.__tlpAnchorHooked = true;
                  var origClick = proto.click;
                  proto.click = function(){
                    try{
                      var href = this.href || '';
                      if(this.hasAttribute('download') &&
                         (href.indexOf('data:') === 0 || href.indexOf('blob:') === 0)){
                        var b = bridge();
                        if(b){ b.handleLink(href, this.getAttribute('download') || '', this.type || ''); return; }
                      }
                    }catch(e){}
                    return origClick.apply(this, arguments);
                  };
                }catch(e){}
              }
              function hookPrint(w){
                try{
                  if(!w) return;
                  if(!w.__tlpPrintHooked){
                    w.__tlpPrintHooked = true;
                    w.__tlpPrint = w.print;
                    w.print = function(){
                      var id = 'f0';
                      try{ id = w.__tlpFrameId || 'f0'; }catch(e){}
                      var b = bridge();
                      if(b){
                        try{ b.printFrame(id); return; }catch(e){}
                      }
                      try{ if(typeof w.__tlpPrint === 'function') return w.__tlpPrint(); }catch(e){}
                    };
                  }
                }catch(e){}
              }
              function all(){
                var fs = frames();
                for(var i=0;i<fs.length;i++){
                  try{ fs[i].__tlpFrameId = 'f' + i; }catch(e){}
                  hookAnchor(fs[i]);
                  hookPrint(fs[i]);
                }
              }
              all();
              if(!window.__tlpPrintTimer){
                window.__tlpPrintTimer = setInterval(all, 600);
              }
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(js, null)
    }

    @JavascriptInterface
    fun handleLink(url: String?, fileName: String?, mime: String?) {
        val href = url ?: return
        val disposition = fileName?.takeIf { it.isNotBlank() }?.let {
            "filename=\"" + it.replace("\"", "") + "\""
        }
        when {
            href.startsWith("data:", ignoreCase = true) ->
                saveDataUrl(href, disposition, mime)
            href.startsWith("blob:", ignoreCase = true) -> runOnUiThread {
                handleBlobDownload(href, disposition, mime)
            }
            else -> runOnUiThread {
                enqueueHttpDownload(href, null, disposition, mime)
            }
        }
    }

    // ------------------------------------------------------------------
    // downloads
    // ------------------------------------------------------------------

    private fun handleDownload(
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?
    ) {
        if (url.isNullOrBlank()) return
        when {
            url.startsWith("data:", ignoreCase = true) ->
                saveDataUrl(url, contentDisposition, mimetype)
            url.startsWith("blob:", ignoreCase = true) ->
                handleBlobDownload(url, contentDisposition, mimetype)
            else -> enqueueHttpDownload(url, userAgent, contentDisposition, mimetype)
        }
    }

    private fun enqueueHttpDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?
    ) {
        try {
            val name = filenameFromDisposition(contentDisposition)
                ?: URLUtil.guessFileName(url, contentDisposition, mimetype)
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
            val request = android.app.DownloadManager.Request(Uri.parse(url))
                .setMimeType(mimetype)
                .setTitle(name)
                .setDescription(getString(R.string.app_name))
                .setNotificationVisibility(
                    android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
            if (!userAgent.isNullOrBlank()) request.addRequestHeader("User-Agent", userAgent)
            try {
                request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "Teachers Lesson Plan/$name"
                )
                manager.enqueue(request)
            } catch (_: Exception) {
                val fallback = android.app.DownloadManager.Request(Uri.parse(url))
                    .setMimeType(mimetype)
                    .setTitle(name)
                    .setDescription(getString(R.string.app_name))
                    .setNotificationVisibility(
                        android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    .setDestinationInExternalFilesDir(
                        this,
                        Environment.DIRECTORY_DOWNLOADS,
                        "Teachers Lesson Plan/$name"
                    )
                manager.enqueue(fallback)
            }
            Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveDataUrl(url: String, contentDisposition: String?, mimeHint: String?) {
        val comma = url.indexOf(',')
        if (comma < 0) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val meta = url.substring(5, comma)
        val dataPart = url.substring(comma + 1)
        val isBase64 = meta.contains(";base64", ignoreCase = true)
        val mime = meta.substringBefore(';').ifBlank {
            mimeHint?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        }
        Thread {
            try {
                val bytes = if (isBase64) {
                    Base64.decode(dataPart, Base64.DEFAULT)
                } else {
                    URLDecoder.decode(dataPart.replace("+", "%2B"), "UTF-8")
                        .toByteArray(Charsets.UTF_8)
                }
                val name = filenameFromDisposition(contentDisposition)
                    ?: ("LessonPlan-" + System.currentTimeMillis() + extensionFor(mime))
                saveBytes(name, mime, bytes)
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun handleBlobDownload(url: String, contentDisposition: String?, mimetype: String?) {
        val mime = mimetype?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val name = filenameFromDisposition(contentDisposition)
            ?: ("LessonPlan-" + System.currentTimeMillis() + extensionFor(mime))
        val js = """
            (function(){
              fetch(${JSONObject.quote(url)})
                .then(function(r){ return r.blob(); })
                .then(function(b){
                  var fr = new FileReader();
                  fr.onloadend = function(){
                    var res = fr.result;
                    var i = res.indexOf(',');
                    TLPAndroid.saveBase64(
                      ${JSONObject.quote(name)},
                      b.type || ${JSONObject.quote(mime)},
                      res.substring(i + 1)
                    );
                  };
                  fr.readAsDataURL(b);
                })
                .catch(function(e){});
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(js, null)
    }

    @JavascriptInterface
    fun saveBase64(fileName: String?, mime: String?, base64: String?) {
        try {
            val data = base64 ?: return
            val mimeType = mime?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            val safeName = fileName?.takeIf { it.isNotBlank() }
                ?: ("LessonPlan-" + System.currentTimeMillis() + extensionFor(mimeType))
            saveBytes(safeName, mimeType, Base64.decode(data, Base64.DEFAULT))
        } catch (_: Exception) {
            runOnUiThread {
                Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun sanitizeFileName(rawName: String, mime: String?): String =
        rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
            .ifBlank { "LessonPlan-" + System.currentTimeMillis() + extensionFor(mime) }

    private fun saveBytes(rawName: String, mime: String, bytes: ByteArray) {
        val safeName = sanitizeFileName(rawName, mime)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // Android 6-9 need the legacy storage permission to appear in
            // the public Downloads folder. Ask once, then continue the save.
            pendingLegacySave = PendingSave(rawName, mime, bytes)
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_LEGACY_STORAGE
            )
            return
        }
        writeBytesToDownloads(rawName, mime, bytes)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_LEGACY_STORAGE) return
        val pending = pendingLegacySave ?: return
        pendingLegacySave = null
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            writeBytesToDownloads(pending.name, pending.mime, pending.bytes)
        } else {
            val safeName = sanitizeFileName(pending.name, pending.mime)
            try {
                saveLegacy(safeName, pending.bytes)
            } catch (_: Exception) {
                Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun writeBytesToDownloads(rawName: String, mime: String, bytes: ByteArray) {
        val safeName = sanitizeFileName(rawName, mime)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/Teachers Lesson Plan"
                    )
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    notifySaved(safeName, false)
                } else {
                    saveLegacy(safeName, bytes)
                }
            } else {
                saveLegacy(safeName, bytes)
            }
        } catch (_: Exception) {
            try {
                saveLegacy(safeName, bytes)
            } catch (_: Exception) {
                Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun saveLegacy(safeName: String, bytes: ByteArray) {
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Teachers Lesson Plan"
        )
        var savedPublic = true
        var dir = publicDir
        try {
            if (!dir.exists()) savedPublic = dir.mkdirs()
            val target = File(dir, safeName)
            FileOutputStream(target).use { it.write(bytes) }
            if (savedPublic) {
                try {
                    sendBroadcast(
                        Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(target))
                    )
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
            savedPublic = false
            dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Teachers Lesson Plan")
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(File(dir, safeName)).use { it.write(bytes) }
        }
        notifySaved(safeName, !savedPublic, dir.absolutePath)
    }

    private fun notifySaved(name: String, appFolder: Boolean, fullPath: String? = null) {
        runOnUiThread {
            val msg = if (appFolder) {
                getString(R.string.download_saved_app, fullPath ?: name)
            } else {
                getString(R.string.download_saved, name)
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun filenameFromDisposition(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        return try {
            val star = Regex(
                "filename\\*\\s*=\\s*(?:UTF-8'')?([^;]+)",
                RegexOption.IGNORE_CASE
            ).find(cd)?.groupValues?.getOrNull(1)
            if (star != null) {
                URLDecoder.decode(star.trim().trim('"'), "UTF-8")
            } else {
                val plain = Regex(
                    "filename\\s*=\\s*\"([^\"]+)\"|filename\\s*=\\s*([^;]+)",
                    RegexOption.IGNORE_CASE
                ).find(cd)
                plain?.let {
                    it.groupValues[1].ifBlank { it.groupValues[2] }.trim().trim('"')
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extensionFor(mime: String?): String {
        val m = mime?.lowercase().orEmpty()
        return when {
            m.contains("word") -> ".doc"
            m.contains("pdf") -> ".pdf"
            m.contains("excel") || m.contains("spreadsheet") -> ".xls"
            m.contains("powerpoint") || m.contains("presentation") -> ".ppt"
            m.contains("zip") -> ".zip"
            m.contains("apk") -> ".apk"
            m.startsWith("image/") -> "." + m.substringAfter('/').substringBefore(';')
            m.startsWith("audio/") -> "." + m.substringAfter('/').substringBefore(';')
            m.startsWith("video/") -> "." + m.substringAfter('/').substringBefore(';')
            m.startsWith("text/") -> ".txt"
            else -> ""
        }
    }

    // ------------------------------------------------------------------
    // printing / PDF
    // ------------------------------------------------------------------

    @JavascriptInterface
    fun printPage() = printFrame("f0")

    /**
     * Prints the frame that called window.print().
     *
     * Lesson plan pages wrap the planner (served from /lp/N/) in an iframe and
     * block printing of the wrapper itself; printing the wrapper would produce
     * a "Printing is disabled" page. For any iframe we serialise that frame's
     * current document (with form values and without scripts) and print it
     * from a dedicated off-screen WebView so the planner's own print CSS and
     * generated plan are used.
     */
    @JavascriptInterface
    fun printFrame(frameId: String?) {
        val id = frameId?.takeIf { Regex("f\\d+").matches(it) } ?: "f0"
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (id == "f0") {
                printWebView(binding.webView, "Teacher Lesson Plan")
                return@runOnUiThread
            }
            Toast.makeText(this, R.string.print_preparing, Toast.LENGTH_SHORT).show()
            binding.webView.evaluateJavascript(buildFrameSerializeJs(id)) { raw ->
                if (isFinishing || isDestroyed) return@evaluateJavascript
                val payload = decodeJsString(raw)
                var pageUrl = ""
                var html = ""
                if (payload != null) {
                    try {
                        val obj = JSONObject(payload)
                        pageUrl = obj.optString("url")
                        html = obj.optString("html")
                    } catch (_: Exception) {
                    }
                }
                if (html.isBlank()) {
                    printWebView(binding.webView, "Teacher Lesson Plan")
                } else {
                    printExtractedHtml(pageUrl.ifBlank { "about:blank" }, html)
                }
            }
        }
    }

    private fun decodeJsString(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            org.json.JSONArray("[$raw]").getString(0)
        } catch (_: Exception) {
            null
        }
    }

    private fun buildFrameSerializeJs(frameId: String): String {
        val idLiteral = JSONObject.quote(frameId)
        return """
            (function(){
              try{
                var list = [window];
                (function walk(doc){
                  var fs = doc.querySelectorAll('iframe,frame');
                  for (var i=0;i<fs.length;i++){
                    try{
                      var cw = fs[i].contentWindow;
                      if (cw && cw.document){ list.push(cw); walk(cw.document); }
                    }catch(e){}
                  }
                })(document);
                var id = $idLiteral;
                var idx = 0;
                if (id && id.charAt(0) === 'f') idx = parseInt(id.substring(1), 10) || 0;
                var f = list[idx] || window;
                var doc = f.document;
                var clone = doc.documentElement.cloneNode(true);
                var src = doc.querySelectorAll('input,textarea,select');
                var dst = clone.querySelectorAll('input,textarea,select');
                for (var i=0;i<src.length && i<dst.length;i++){
                  try{
                    var s = src[i], d = dst[i], tag = s.tagName;
                    if (tag === 'INPUT'){
                      var ty = (s.type || '').toLowerCase();
                      if (ty === 'checkbox' || ty === 'radio'){
                        if (s.checked) d.setAttribute('checked','checked'); else d.removeAttribute('checked');
                      } else {
                        d.setAttribute('value', s.value);
                      }
                    } else if (tag === 'TEXTAREA'){
                      d.textContent = s.value;
                    } else if (tag === 'SELECT'){
                      var os = d.querySelectorAll('option');
                      for (var j=0;j<os.length;j++){
                        if (os[j].value === s.value) os[j].setAttribute('selected','selected');
                        else os[j].removeAttribute('selected');
                      }
                    }
                  }catch(e){}
                }
                var sc = clone.querySelectorAll('script');
                for (var k=0;k<sc.length;k++) sc[k].parentNode.removeChild(sc[k]);
                var dt = doc.doctype ? ('<!DOCTYPE ' + doc.doctype.name + '>') : '<!DOCTYPE html>';
                var url = '';
                try{ url = String(f.location.href); }catch(e){ url = String(location.href); }
                var pa = clone.querySelector('#printable-area');
                if (pa) {
                  // Standalone print document: only the generated plan, the
                  // page's styles and overrides that neutralise the site's
                  // print rules (which rely on hiding the whole wrapper).
                  var head = '<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><base href="' + url.replace(/"/g, '&quot;') + '">';
                  var hs = doc.head ? doc.head.children : [];
                  for (var h=0;h<hs.length;h++) {
                    var he = hs[h];
                    try {
                      if (!he.tagName) continue;
                      var tn = he.tagName.toUpperCase();
                      if (tn === 'STYLE') {
                        head += '<style>' + he.textContent + '</style>';
                      } else if (tn === 'LINK' && (he.getAttribute('rel') || '').toLowerCase() === 'stylesheet' && he.href) {
                        head += '<link rel="stylesheet" href="' + String(he.href).replace(/"/g, '&quot;') + '">';
                      }
                    } catch(e){}
                  }
                  head += '<style>'
                    + 'html,body{background:#ffffff !important;margin:0 !important;padding:0 !important;height:auto !important;min-height:0 !important;color:#111111 !important;-webkit-print-color-adjust:exact !important;print-color-adjust:exact !important;}'
                    + 'body{font-family:"Times New Roman",Times,serif;line-height:1.4;}'
                    + 'body *{visibility:visible !important;}'
                    + '#printable-area{display:block !important;visibility:visible !important;position:static !important;left:auto !important;top:auto !important;width:auto !important;max-width:100% !important;margin:0 auto !important;padding:24px 28px 28px !important;border:none !important;border-radius:0 !important;box-shadow:none !important;background:#ffffff !important;color:#111111 !important;overflow:visible !important;font-size:12pt !important;box-sizing:border-box !important;}'
                    + '#printable-area table{width:100% !important;max-width:100% !important;border-collapse:collapse !important;}'
                    + '@page{margin:12mm;}'
                    + '@media print{.download-buttons,.header,.tabs,#input-tab{display:none !important;}}'
                    + '</style>';
                  var bclass = clone.body ? clone.body.getAttribute('class') : '';
                  html = dt + '<html><head>' + head + '</head><body' + (bclass ? ' class="' + bclass.replace(/"/g, '&quot;') + '"' : '') + '>' + pa.outerHTML + '</body></html>';
                } else {
                  html = dt + clone.outerHTML;
                }
                return JSON.stringify({ url: url, html: html });
              }catch(e){
                return JSON.stringify({ url: '', html: '' });
              }
            })()
        """.trimIndent()
    }

    private fun printWebView(web: WebView, jobName: String) {
        try {
            Toast.makeText(this, R.string.print_preparing, Toast.LENGTH_SHORT).show()
            val printManager = getSystemService(Context.PRINT_SERVICE) as PrintManager
            val adapter = web.createPrintDocumentAdapter(jobName)
            printManager.print(jobName, adapter, PrintAttributes.Builder().build())
        } catch (e: Exception) {
            Log.w("LocalHtmlActivity", "print failed", e)
        }
    }

    private fun printExtractedHtml(baseUrl: String, html: String) {
        try {
            val density = resources.displayMetrics.density
            val pageWidthPx = (PRINT_VIEW_WIDTH_DP * density).toInt().coerceAtLeast(1)
            val pageHeightPx = (pageWidthPx * PAGE_HEIGHT_PT / PAGE_WIDTH_PT).toInt().coerceAtLeast(1)
            val printView = WebView(this).apply {
                // JavaScript is only used to measure the content height.
                // The serialised print document contains no scripts.
                settings.javaScriptEnabled = true
                settings.loadsImagesAutomatically = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.builtInZoomControls = false
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                // Software rendering lets the page be drawn page-by-page
                // straight into a PDF document.
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                setBackgroundColor(android.graphics.Color.WHITE)
            }
            val holder = FrameLayout(this).apply {
                // Kept VISIBLE (but placed behind the activity content) so the
                // WebView keeps producing frames while it is scrolled.
                visibility = View.VISIBLE
                clipChildren = false
                isClickable = false
                isFocusable = false
                setBackgroundColor(android.graphics.Color.WHITE)
                addView(
                    printView,
                    FrameLayout.LayoutParams(pageWidthPx, pageHeightPx)
                )
            }
            val overlay = findViewById<ViewGroup>(android.R.id.content) ?: binding.root
            overlay.clipChildren = false
            overlay.addView(
                holder,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            printContainers.add(holder)

            printView.webViewClient = object : WebViewClient() {
                private var started = false

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (started) return
                    started = true
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (isFinishing || isDestroyed) return@postDelayed
                        try {
                            val page = view ?: return@postDelayed
                            // Render the generated plan into a PDF file in
                            // Downloads. The system print dialog is kept only
                            // as a fallback.
                            renderWebViewToPdf(page, "Teacher Lesson Plan")
                        } catch (e: Exception) {
                            Log.w("LocalHtmlActivity", "PDF render failed", e)
                            printWebView(binding.webView, "Teacher Lesson Plan")
                        }
                    }, 700L)
                }
            }
            printView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
        } catch (e: Exception) {
            Log.w("LocalHtmlActivity", "print extraction failed", e)
            printWebView(binding.webView, "Teacher Lesson Plan")
        }
    }

    /**
     * Renders the prepared print WebView into a PDF file without any dialog
     * (the system print dialog is kept only as a fallback).
     *
     * The page is laid out on a 794dp-wide WebView (= A4 width in CSS px) and
     * drawn page by page (scroll + draw) into an A4 PdfDocument, then saved
     * to Downloads/Teachers Lesson Plan/.
     */
    private fun renderWebViewToPdf(web: WebView, jobName: String) {
        if (isFinishing || isDestroyed) return
        val viewW = web.width
        val viewH = web.height
        if (viewW <= 0 || viewH <= 0) {
            printWebView(web, jobName)
            return
        }
        // Before measuring, paginate the throw-away print copy: blocks that
        // would be cut by an A4 page boundary (table rows, content boxes,
        // headings) get a gap inserted above them so they move intact onto
        // the next page. Runs in passes because pushing one block can shift
        // the blocks after it.
        val measureJs = """
            (function(){
              try {
                var H = window.innerHeight || 0;
                var pa = document.querySelector('#printable-area');
                if (H > 0 && pa) {
                  var EPS = 0.6;
                  var changed = false;
                  function insertGap(el, gap) {
                    if (!(gap > 0.5)) return false;
                    if (el.tagName === 'TR') {
                      var tr = document.createElement('tr');
                      tr.className = 'tlp-page-gap';
                      tr.style.border = 'none';
                      tr.style.background = 'transparent';
                      var td = document.createElement('td');
                      var cols = 0;
                      for (var c = 0; c < el.children.length; c++) {
                        cols += (parseInt(el.children[c].getAttribute('colspan') || '1', 10) || 1);
                      }
                      td.colSpan = cols || 1;
                      td.style.height = gap + 'px';
                      td.style.padding = '0';
                      td.style.border = 'none';
                      td.style.background = 'transparent';
                      td.style.lineHeight = '0';
                      td.style.fontSize = '0';
                      tr.appendChild(td);
                      el.parentNode.insertBefore(tr, el);
                      changed = true;
                      return true;
                    }
                    var sp = document.createElement('div');
                    sp.className = 'tlp-page-gap';
                    sp.style.cssText = 'height:' + gap + 'px;margin:0;padding:0;border:0;line-height:0;font-size:0;overflow:hidden;';
                    el.parentNode.insertBefore(sp, el);
                    changed = true;
                    return true;
                  }
                  function pushToNextPage(el, firstGap) {
                    var h = el.getBoundingClientRect().height;
                    if (!(h > 0.5) || h > H) return;
                    var pending = firstGap || 0;
                    for (var attempt = 0; attempt < 4; attempt++) {
                      if (pending > 0.5) {
                        insertGap(el, pending);
                        pending = 0;
                        continue;
                      }
                      var r = el.getBoundingClientRect();
                      var top = r.top + window.scrollY;
                      var bottom = top + r.height;
                      var b = (Math.floor((top + EPS) / H) + 1) * H;
                      if (bottom <= b + EPS) break;
                      var gap = b - top;
                      // Already at a page start (sub-pixel rounding): the
                      // block fits on this page, don't jump a whole page.
                      if (!(gap > EPS)) break;
                      insertGap(el, gap);
                    }
                  }
                  for (var pass = 0; pass < 8; pass++) {
                    changed = false;
                    var els = Array.prototype.slice.call(pa.querySelectorAll('tr, .content-section, h1, h2, h3, h4'));
                    for (var i = 0; i < els.length; i++) {
                      var el = els[i];
                      if (el.classList && el.classList.contains('tlp-page-gap')) continue;
                      var r = el.getBoundingClientRect();
                      var top = r.top + window.scrollY;
                      var bottom = top + r.height;
                      if (!(r.height > 0.5) || r.height > H) continue;
                      var boundary = (Math.floor((top + EPS) / H) + 1) * H;
                      var crossing = bottom > boundary + EPS;
                      var tag = el.tagName;
                      var isHead = (tag === 'H1' || tag === 'H2' || tag === 'H3' || tag === 'H4');
                      if (!crossing && isHead) {
                        var nx = el.nextElementSibling;
                        while (nx && nx.classList && nx.classList.contains('tlp-page-gap')) nx = nx.nextElementSibling;
                        if (nx) {
                          var nr = nx.getBoundingClientRect();
                          var nTop = nr.top + window.scrollY;
                          var nPage = Math.floor((nTop + EPS) / H);
                          var curPage = Math.floor((top + EPS) / H);
                          if (nPage > curPage) {
                            var target = nPage * H;
                            if (target > top + EPS) {
                              pushToNextPage(el, target - top);
                              continue;
                            }
                          } else if (nTop < boundary + EPS && nTop + Math.min(nr.height, 90) > boundary + EPS) {
                            crossing = true;
                          }
                        }
                      }
                      if (crossing) pushToNextPage(el, 0);
                    }
                    if (!changed) break;
                  }
                }
              } catch (e) {}
              try {
                var doc = document;
                var vh = window.innerHeight || 0;
                if (!(vh > 0)) return '';
                // Use the bottom of the last real element instead of
                // scrollHeight: trailing padding/margins would otherwise
                // create an extra blank page.
                var bottom = 0;
                var pa = doc.querySelector('#printable-area');
                if (pa) {
                  var nodes = pa.querySelectorAll('*');
                  for (var k = 0; k < nodes.length; k++) {
                    var n = nodes[k];
                    if (n.classList && n.classList.contains('tlp-page-gap')) continue;
                    var nr = n.getBoundingClientRect();
                    if (!(nr.width > 0.5) || !(nr.height > 0.5)) continue;
                    var nb = nr.bottom + window.scrollY;
                    if (nb > bottom) bottom = nb;
                  }
                }
                var h = Math.max(bottom, pa ? (pa.getBoundingClientRect().bottom + window.scrollY) : 0);
                if (!(h > 0)) h = Math.max(doc.documentElement.scrollHeight, doc.body ? doc.body.scrollHeight : 0);
                if (!(h > 0)) return '';
                return String(Math.ceil(h)) + ':' + String(Math.ceil(vh));
              } catch (e) { return ''; }
            })()
        """.trimIndent()
        web.evaluateJavascript(measureJs) { raw ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val value = decodeJsString(raw).orEmpty()
            val contentCss = value.substringBefore(':').toFloatOrNull() ?: 0f
            val pageCss = value.substringAfter(':', "").toFloatOrNull() ?: 0f
            if (contentCss <= 0f || pageCss <= 0f) {
                printWebView(web, jobName)
                return@evaluateJavascript
            }
            val pages = kotlin.math.ceil(contentCss / pageCss).toInt().coerceIn(1, 200)
            Log.d(TAG, "measure: contentCss=$contentCss pageCss=$pageCss pages=$pages view=${viewW}x${viewH}")
            // Grow the print WebView to the full plan height in one go. A
            // single tall software-rendered WebView can be drawn slice by
            // slice into A4 pages; scrolling the WebView per page is not
            // reliable for off-screen drawing.
            val totalHeightPx = pages.toLong() * viewH.toLong()
            if (pages > MAX_DIRECT_PDF_PAGES || totalHeightPx > 16000L) {
                printWebView(web, jobName)
                return@evaluateJavascript
            }
            val lp = web.layoutParams
            lp.height = totalHeightPx.toInt()
            web.layoutParams = lp
            Handler(Looper.getMainLooper()).postDelayed({
                if (isFinishing || isDestroyed) return@postDelayed
                writeTallWebViewPdf(web, pages, viewW, viewH, jobName)
            }, 450L)
        }
    }

    private fun writeTallWebViewPdf(web: WebView, pages: Int, viewW: Int, viewH: Int, jobName: String) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val cacheFile = File(cacheDir, "lesson-plan-$stamp.pdf")
        try {
            val pdf = android.graphics.pdf.PdfDocument()
            val scale = PAGE_WIDTH_PT / viewW.toFloat()
            try {
                for (i in 0 until pages) {
                    val info = android.graphics.pdf.PdfDocument.PageInfo.Builder(
                        PAGE_WIDTH_PT,
                        PAGE_HEIGHT_PT,
                        i + 1
                    ).create()
                    val page = pdf.startPage(info)
                    val canvas = page.canvas
                    canvas.drawColor(android.graphics.Color.WHITE)
                    val save = canvas.save()
                    canvas.clipRect(0f, 0f, PAGE_WIDTH_PT.toFloat(), PAGE_HEIGHT_PT.toFloat())
                    canvas.scale(scale, scale)
                    canvas.translate(0f, -(i * viewH).toFloat())
                    web.draw(canvas)
                    canvas.restoreToCount(save)
                    pdf.finishPage(page)
                    Log.d(TAG, "rendered tall PDF page ${i + 1}/$pages")
                }
                FileOutputStream(cacheFile).use { pdf.writeTo(it) }
            } finally {
                try {
                    pdf.close()
                } catch (_: Exception) {
                }
            }
            if (cacheFile.length() > 800L) {
                deliverPdfFile(cacheFile)
            } else {
                cacheFile.delete()
                if (!isFinishing && !isDestroyed) printWebView(web, jobName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "tall PDF render failed", e)
            cacheFile.delete()
            if (!isFinishing && !isDestroyed) printWebView(web, jobName)
        }
    }

    private fun deliverPdfFile(file: File) {
        Thread {
            try {
                val bytes = file.readBytes()
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val safeName = "Teacher Lesson Plan-$stamp.pdf"
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    saveBytes(safeName, "application/pdf", bytes)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, R.string.pdf_save_failed, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                file.delete()
            }
        }.start()
    }

    inner class WebBridge {
        @JavascriptInterface
        fun saveBase64(fileName: String?, mime: String?, base64: String?) {
            this@LocalHtmlActivity.saveBase64(fileName, mime, base64)
        }

        @JavascriptInterface
        fun handleLink(url: String?, fileName: String?, mime: String?) {
            this@LocalHtmlActivity.handleLink(url, fileName, mime)
        }

        @JavascriptInterface
        fun printPage() {
            this@LocalHtmlActivity.printPage()
        }

        @JavascriptInterface
        fun printFrame(frameId: String?) {
            this@LocalHtmlActivity.printFrame(frameId)
        }

        @JavascriptInterface
        fun retry() {
            this@LocalHtmlActivity.retry()
        }
    }

    override fun onDestroy() {
        try {
            binding.webView.removeJavascriptInterface("TLPAndroid")
        } catch (_: Exception) {
        }
        for (container in printContainers) {
            try {
                (container.getChildAt(0) as? WebView)?.let {
                    it.stopLoading()
                    it.removeAllViews()
                    it.destroy()
                }
                (container.parent as? ViewGroup)?.removeView(container)
            } catch (_: Exception) {
            }
        }
        printContainers.clear()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_HTML_FILE = "extra_html_file"
        private const val EXTRA_URL = "extra_url"
        private const val REQUEST_LEGACY_STORAGE = 7011
        private const val TAG = "TLP-LocalHtml"
        // A4 in PostScript points (1/72 inch) and the WebView layout width
        // used to render the generated plan (A4 width at 96 CSS dpi).
        private const val PAGE_WIDTH_PT = 595
        private const val PAGE_HEIGHT_PT = 842
        private const val PRINT_VIEW_WIDTH_DP = 794f
        private const val MAX_DIRECT_PDF_PAGES = 10

        fun start(context: Context, title: String, htmlFile: String?, url: String?) {
            val intent = Intent(context, LocalHtmlActivity::class.java)
            intent.putExtra(EXTRA_TITLE, title)
            if (!htmlFile.isNullOrBlank()) intent.putExtra(EXTRA_HTML_FILE, htmlFile)
            if (!url.isNullOrBlank()) intent.putExtra(EXTRA_URL, url)
            context.startActivity(intent)
        }
    }
}
