package teachers.lessonplan

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import org.json.JSONObject
import teachers.lessonplan.ads.AdsManager
import teachers.lessonplan.data.ConfigRepository
import teachers.lessonplan.data.ImageLoader
import teachers.lessonplan.databinding.ActivityMainBinding
import teachers.lessonplan.databinding.ItemBottomNavBinding
import teachers.lessonplan.databinding.SheetInfoBinding
import teachers.lessonplan.databinding.SheetSettingsBinding
import teachers.lessonplan.databinding.SheetTextBinding
import teachers.lessonplan.ui.LocalHtmlActivity
import teachers.lessonplan.ui.SectionFragment
import teachers.lessonplan.util.AppSettings
import teachers.lessonplan.util.PLAY_RATE_URL
import teachers.lessonplan.util.PLAY_STORE_URL
import teachers.lessonplan.util.dp
import teachers.lessonplan.util.openPlayStore
import teachers.lessonplan.util.openUrl
import teachers.lessonplan.util.shareText
import com.google.android.material.R as MaterialR

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var bottomEntries: List<JSONObject> = emptyList()
    private val history = ArrayList<String>()
    private var currentSectionId: String? = null
    private var selectedTab = 0
    private var lastBackPress = 0L
    private var firstFrameDrawn = false
    private var navBarInset = 0

    private val homeId: String
        get() = ConfigRepository.homeSectionId(this)

    private val appName: String
        get() = ConfigRepository.config(this).optString("appName", getString(R.string.app_title))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Colour theme must be in place before the first view is inflated.
        AppSettings.applyTheme(this)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        AppSettings.applyBarAppearance(this)
        applyInsets()
        setupRibbon()
        setupFragmentFonts()

        bottomEntries = ConfigRepository.bottomMenu(this)
        if (savedInstanceState != null) {
            currentSectionId = savedInstanceState.getString(KEY_SECTION)
            selectedTab = savedInstanceState.getInt(KEY_TAB, 0)
            savedInstanceState.getStringArrayList(KEY_HISTORY)?.let {
                history.clear()
                history.addAll(it)
            }
        } else {
            currentSectionId = homeId
        }
        selectedTab = selectedTab.coerceIn(0, (bottomEntries.size - 1).coerceAtLeast(0))

        rebuildBottomNav()

        if (savedInstanceState == null ||
            supportFragmentManager.findFragmentById(R.id.fragmentContainer) == null
        ) {
            val id = currentSectionId ?: homeId
            currentSectionId = id
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragmentContainer, SectionFragment.newInstance(id))
                .commit()
        }
        updateRibbonTitle()
        refreshBottomNav()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })

        binding.root.post {
            if (isFinishing || isDestroyed) return@post
            AppSettings.applyFonts(binding.root)
            firstFrameDrawn = true
            AdsManager.initialize(application)
            AdsManager.loadBanner(this, binding.bannerContainer)
            ConfigRepository.refreshAsync(applicationContext) { result ->
                if (result == ConfigRepository.RESULT_UPDATED && !isFinishing && !isDestroyed) {
                    ImageLoader.invalidate()
                    rebuildContent()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AdsManager.onActivityResumed(this)
        if (firstFrameDrawn) {
            AdsManager.initialize(application)
            AdsManager.loadBanner(this, binding.bannerContainer)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SECTION, currentSectionId)
        outState.putInt(KEY_TAB, selectedTab)
        outState.putStringArrayList(KEY_HISTORY, ArrayList(history))
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            // Coloured ribbon runs behind the status bar.
            binding.root.setPadding(bars.left, 0, bars.right, 0)
            binding.ribbon.updatePadding(top = bars.top)
            navBarInset = bars.bottom
            binding.bottomNav.updatePadding(bottom = bars.bottom)
            insets
        }
    }

    private fun setupFragmentFonts() {
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: FragmentManager,
                    f: Fragment,
                    v: View,
                    savedInstanceState: Bundle?
                ) {
                    AppSettings.applyFonts(v)
                }
            },
            true
        )
    }

    private fun setupRibbon() {
        val start = AppSettings.color(this, R.attr.ribbonStart)
        val end = AppSettings.color(this, R.attr.ribbonEnd)
        binding.ribbon.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(start, end)
        )
        binding.btnBack.setOnClickListener { handleBack() }
        binding.btnShare.setOnClickListener { shareApp() }
        binding.btnSettings.setOnClickListener { openSettings() }
        binding.btnInfo.setOnClickListener { openInfo() }
    }

    // ------------------------------------------------------------------
    // bottom menu (built from config.bottomMenu)
    // ------------------------------------------------------------------

    private fun rebuildBottomNav() {
        binding.bottomNav.removeAllViews()
        val inflater = LayoutInflater.from(this)
        bottomEntries.forEachIndexed { index, entry ->
            val item = ItemBottomNavBinding.inflate(inflater, binding.bottomNav, false)
            item.root.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
            item.navLabel.text = entry.optString("label", "")
            teachers.lessonplan.data.ImageLoader.load(item.navIcon, entry.optString("icon"))
            item.root.setOnClickListener { onBottomTabSelected(index) }
            binding.bottomNav.addView(item.root)
        }
        AppSettings.applyFonts(binding.bottomNav)
    }

    private fun refreshBottomNav() {
        val selectedColor = AppSettings.color(this, R.attr.bottomNavSelected)
        val unselectedColor = AppSettings.color(this, R.attr.bottomNavUnselected)
        for (i in 0 until binding.bottomNav.childCount) {
            val child = binding.bottomNav.getChildAt(i)
            val icon = child.findViewById<ImageView>(R.id.navIcon)
            val label = child.findViewById<TextView>(R.id.navLabel)
            val selected = i == selectedTab
            val color = if (selected) selectedColor else unselectedColor
            icon.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN)
            label.setTextColor(color)
            label.typeface = AppSettings.typeface(
                this,
                if (selected) Typeface.BOLD else Typeface.NORMAL
            )
        }
    }

    private fun onBottomTabSelected(index: Int) {
        val entry = bottomEntries.getOrNull(index) ?: return
        AdsManager.onInteraction(this)
        if (entry.optString("action") == "url") {
            openConfiguredUrl(entry.optString("url"), entry.optBoolean("popup", false))
            return
        }
        val target = entry.optString("section").ifBlank { homeId }
        val sec = ConfigRepository.section(this, target)
        if (sec == null) {
            Toast.makeText(this, R.string.section_missing, Toast.LENGTH_SHORT).show()
            return
        }
        selectedTab = index
        history.clear()
        showSection(target, addHistory = false)
    }

    // ------------------------------------------------------------------
    // section navigation
    // ------------------------------------------------------------------

    private fun showSection(sectionId: String, addHistory: Boolean) {
        val sec = ConfigRepository.section(this, sectionId)
        if (sec == null) {
            Toast.makeText(this, R.string.section_missing, Toast.LENGTH_SHORT).show()
            return
        }
        if (addHistory && currentSectionId != null && currentSectionId != sectionId) {
            history.add(currentSectionId!!)
        }
        currentSectionId = sectionId
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, SectionFragment.newInstance(sectionId))
            .commit()
        updateRibbonTitle()
        refreshBottomNav()
    }

    private fun updateRibbonTitle() {
        val id = currentSectionId
        val sec = ConfigRepository.section(this, id)
        val title = when {
            id == homeId -> appName
            sec != null -> sec.optString("title", appName).ifBlank { appName }
            else -> appName
        }
        binding.ribbonTitle.text = title

        val rootId = bottomEntries.getOrNull(selectedTab)?.optString("section").orEmpty()
        val showBack = id != null && id != homeId && id != rootId
        binding.btnBack.visibility = if (showBack) View.VISIBLE else View.GONE
    }

    private fun syncTabToSection(sectionId: String) {
        val index = bottomEntries.indexOfFirst {
            it.optString("action") != "url" && it.optString("section") == sectionId
        }
        if (index >= 0) selectedTab = index
    }

    private fun handleBack() {
        if (history.isNotEmpty()) {
            val prev = history.removeAt(history.size - 1)
            syncTabToSection(prev)
            showSection(prev, addHistory = false)
            return
        }
        val id = currentSectionId
        if (id != null && id != homeId) {
            val homeIdx = bottomEntries.indexOfFirst { it.optString("section") == homeId }
            if (homeIdx >= 0) selectedTab = homeIdx else selectedTab = 0
            history.clear()
            showSection(homeId, addHistory = false)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastBackPress <= 2500L) {
            finish()
        } else {
            lastBackPress = now
            Toast.makeText(this, R.string.press_back_again, Toast.LENGTH_SHORT).show()
        }
    }

    /** Called by the section screens when an option card is tapped. */
    fun onItemClick(item: JSONObject) {
        AdsManager.onInteraction(this)
        val rewardKey = item.optString("rewardKey")
        if (rewardKey.isNotBlank()) {
            AdsManager.onLessonPlanOpen(this, rewardKey) {
                if (!isFinishing && !isDestroyed) performItemAction(item)
            }
        } else {
            performItemAction(item)
        }
    }

    private fun performItemAction(item: JSONObject) {
        when (item.optString("action")) {
            "section" -> {
                val sid = item.optString("section")
                val sec = ConfigRepository.section(this, sid)
                if (sec == null) {
                    Toast.makeText(this, R.string.section_missing, Toast.LENGTH_SHORT).show()
                    return
                }
                when (sec.optString("type")) {
                    "html" -> LocalHtmlActivity.start(
                        this,
                        sec.optString("title", item.optString("title")),
                        htmlFile = sec.optString("htmlFile").ifBlank { null },
                        url = null
                    )
                    "url" -> {
                        val url = sec.optString("url")
                        if (item.optBoolean("popup", false)) {
                            LocalHtmlActivity.start(
                                this,
                                sec.optString("title", item.optString("title")),
                                htmlFile = null,
                                url = url
                            )
                        } else {
                            openUrl(this, url)
                        }
                    }
                    else -> showSection(sid, addHistory = true)
                }
            }
            "url" -> {
                openConfiguredUrl(
                    item.optString("url"),
                    item.optBoolean("popup", false),
                    item.optString("title")
                )
            }
            "html" -> LocalHtmlActivity.start(
                this,
                item.optString("title"),
                htmlFile = item.optString("htmlFile").ifBlank { null },
                url = null
            )
            else -> {
                val url = item.optString("url")
                if (url.isNotBlank()) {
                    openConfiguredUrl(url, item.optBoolean("popup", false), item.optString("title"))
                }
            }
        }
    }

    private fun openConfiguredUrl(url: String, popup: Boolean, title: String = "") {
        if (url.isBlank()) return
        if (popup) {
            LocalHtmlActivity.start(this, title, htmlFile = null, url = url)
        } else {
            openUrl(this, url)
        }
    }

    // ------------------------------------------------------------------
    // share
    // ------------------------------------------------------------------

    private fun shareApp() {
        val config = ConfigRepository.config(this)
        val subject = config.optString("shareSubject", appName)
        val text = config.optString("shareText", "")
        if (text.isBlank()) {
            shareText(this, subject, getString(R.string.play_store_link_text), getString(R.string.share_chooser))
        } else {
            shareText(this, subject, text, getString(R.string.share_chooser))
        }
    }

    /** Called by AdsManager when the rewarded "no ads" window starts. */
    fun onAdFreeChanged() {
        if (::binding.isInitialized) {
            AdsManager.loadBanner(this, binding.bannerContainer)
        }
    }

    private fun rebuildContent() {
        bottomEntries = ConfigRepository.bottomMenu(this)
        selectedTab = selectedTab.coerceIn(0, (bottomEntries.size - 1).coerceAtLeast(0))
        rebuildBottomNav()
        val id = currentSectionId?.let { if (ConfigRepository.section(this, it) != null) it else null }
            ?: homeId
        currentSectionId = id
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, SectionFragment.newInstance(id))
            .commit()
        updateRibbonTitle()
        refreshBottomNav()
        // Apply remote "ads" switches from the refreshed config right away
        // (hide/show the banner, preload or drop full-screen ads).
        AdsManager.onConfigChanged(this)
        AdsManager.loadBanner(this, binding.bannerContainer)
    }

    // ------------------------------------------------------------------
    // settings
    // ------------------------------------------------------------------

    private fun padSheetAboveNavigationBar(content: View) {
        if (navBarInset <= 0) return
        content.setPadding(
            content.paddingLeft,
            content.paddingTop,
            content.paddingRight,
            content.paddingBottom + navBarInset
        )
    }

    private fun openSettings() {
        val dialog = BottomSheetDialog(this)
        val sheet = SheetSettingsBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        padSheetAboveNavigationBar(sheet.root)
        AppSettings.applyFonts(sheet.root)

        val startFont = AppSettings.fontIndex(this)
        val startSize = AppSettings.fontSize(this)
        val startTheme = AppSettings.themeIndex(this)

        var fontSel = startFont
        var sizeSel = startSize
        var themeSel = startTheme

        fun refreshPreview() {
            sheet.fontSizeValue.text = sizeSel.toString()
            sheet.fontPreview.textSize = sizeSel.toFloat()
            sheet.fontPreview.typeface =
                Typeface.create(AppSettings.FONT_FAMILIES[fontSel], Typeface.NORMAL)
        }

        // --- font family -------------------------------------------------
        val chipIds = IntArray(AppSettings.FONT_LABELS.size)
        AppSettings.FONT_LABELS.forEachIndexed { index, labelRes ->
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = getString(labelRes)
                isCheckable = true
                isChecked = index == startFont
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(AppSettings.FONT_FAMILIES[index], Typeface.NORMAL)
            }
            chipIds[index] = chip.id
            sheet.fontChips.addView(chip)
        }
        sheet.fontChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val index = chipIds.indexOf(checkedIds.firstOrNull() ?: -1)
            if (index >= 0) {
                fontSel = index
                refreshPreview()
            }
        }

        // --- font size ---------------------------------------------------
        sheet.fontSizeSlider.value = startSize.toFloat()
        sheet.fontSizeSlider.addOnChangeListener { _, value, _ ->
            sizeSel = value.toInt().coerceIn(AppSettings.MIN_FONT_SIZE, AppSettings.MAX_FONT_SIZE)
            refreshPreview()
        }

        // --- colour theme -------------------------------------------------
        val rings = ArrayList<View>()
        val checks = ArrayList<TextView>()
        val names = ArrayList<TextView>()

        fun refreshThemes() {
            val onSurface = MaterialColors.getColor(sheet.root, MaterialR.attr.colorOnSurface)
            val onSurfaceVariant =
                MaterialColors.getColor(sheet.root, MaterialR.attr.colorOnSurfaceVariant)
            for (i in AppSettings.THEME_OVERLAYS.indices) {
                val selected = i == themeSel
                (rings[i].background as GradientDrawable).setStroke(
                    dp(if (selected) 2 else 1),
                    if (selected) onSurface else onSurfaceVariant
                )
                checks[i].visibility = if (selected) View.VISIBLE else View.GONE
                names[i].setTextColor(if (selected) onSurface else onSurfaceVariant)
                names[i].setTypeface(
                    Typeface.create(
                        AppSettings.FONT_FAMILIES[fontSel],
                        if (selected) Typeface.BOLD else Typeface.NORMAL
                    )
                )
            }
        }

        for (i in AppSettings.THEME_OVERLAYS.indices) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(0, 0, 0, dp(10))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    themeSel = i
                    refreshThemes()
                }
            }

            val ring = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), Color.GRAY)
                }
            }
            val circle = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ContextCompat.getColor(this@MainActivity, AppSettings.THEME_SWATCH[i]))
                    setStroke(
                        dp(1),
                        ContextCompat.getColor(this@MainActivity, AppSettings.THEME_SWATCH_BG[i])
                    )
                }
            }
            val check = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                text = "✓"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    ContextCompat.getColor(this@MainActivity, AppSettings.THEME_SWATCH_BG[i])
                )
                visibility = View.GONE
            }
            val name = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                maxLines = 1
                text = getString(AppSettings.THEME_LABELS[i])
            }

            ring.addView(circle)
            ring.addView(check)
            item.addView(ring)
            item.addView(name)
            sheet.themeRow.addView(item)

            rings.add(ring)
            checks.add(check)
            names.add(name)
        }

        sheet.resetButton.setOnClickListener {
            fontSel = AppSettings.DEFAULT_FONT_INDEX
            sizeSel = AppSettings.DEFAULT_FONT_SIZE
            themeSel = AppSettings.DEFAULT_THEME_INDEX
            sheet.fontChips.check(chipIds[fontSel])
            sheet.fontSizeSlider.value = sizeSel.toFloat()
            refreshPreview()
            refreshThemes()
        }
        sheet.doneButton.setOnClickListener { dialog.dismiss() }

        refreshPreview()
        refreshThemes()

        dialog.setOnDismissListener {
            if (fontSel != startFont || sizeSel != startSize || themeSel != startTheme) {
                AppSettings.save(this, fontSel, sizeSel, themeSel)
                recreate()
            }
        }
        dialog.show()
    }

    // ------------------------------------------------------------------
    // info: privacy, rating, about, refresh content
    // ------------------------------------------------------------------

    private fun openInfo() {
        val dialog = BottomSheetDialog(this)
        val sheet = SheetInfoBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        padSheetAboveNavigationBar(sheet.root)
        AppSettings.applyFonts(sheet.root)

        sheet.versionText.text = getString(R.string.info_version, BuildConfig.VERSION_NAME)
        sheet.closeButton.setOnClickListener { dialog.dismiss() }
        sheet.playStoreLink.setOnClickListener {
            openPlayStore(
                this,
                ConfigRepository.config(this).optString("playStoreUrl", PLAY_STORE_URL)
            )
        }
        sheet.rowPrivacy.setOnClickListener {
            dialog.dismiss()
            showTextSheet(getString(R.string.privacy_title), getString(R.string.privacy_body))
        }
        sheet.rowAbout.setOnClickListener {
            dialog.dismiss()
            showTextSheet(getString(R.string.about_title), getString(R.string.about_body))
        }
        sheet.rowRate.setOnClickListener { openPlayStore(this, PLAY_RATE_URL) }
        sheet.rowRefresh.setOnClickListener {
            Toast.makeText(this, R.string.refresh_checking, Toast.LENGTH_SHORT).show()
            ConfigRepository.refreshAsync(this, force = true) { result ->
                if (isFinishing || isDestroyed) return@refreshAsync
                when (result) {
                    ConfigRepository.RESULT_UPDATED -> {
                        if (dialog.isShowing) dialog.dismiss()
                        ImageLoader.invalidate()
                        rebuildContent()
                        Toast.makeText(this, R.string.refresh_updated, Toast.LENGTH_SHORT).show()
                    }
                    ConfigRepository.RESULT_UPTODATE -> {
                        // The JSON may be unchanged while an image was replaced
                        // on GitHub: re-check images and redraw the screen too.
                        ImageLoader.invalidate()
                        rebuildContent()
                        Toast.makeText(this, R.string.refresh_uptodate, Toast.LENGTH_SHORT).show()
                    }
                    ConfigRepository.RESULT_OFFLINE ->
                        Toast.makeText(this, R.string.refresh_offline, Toast.LENGTH_SHORT).show()
                    else ->
                        Toast.makeText(this, R.string.refresh_error, Toast.LENGTH_SHORT).show()
                }
            }
        }
        dialog.show()
    }

    private fun showTextSheet(title: String, body: String) {
        val dialog = BottomSheetDialog(this)
        val sheet = SheetTextBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        padSheetAboveNavigationBar(sheet.root)
        dialog.behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.85f).toInt()
        dialog.behavior.isDraggable = false
        sheet.textTitle.text = title
        sheet.textBody.text = body
        AppSettings.applyFonts(sheet.root)
        sheet.closeButton.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    companion object {
        private const val KEY_SECTION = "section_id"
        private const val KEY_TAB = "selected_tab"
        private const val KEY_HISTORY = "section_history"
    }
}
