package teachers.lessonplan.util

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import teachers.lessonplan.R

/**
 * Persisted, app-wide preferences: font family, content text size and the
 * colour theme. The default theme is "Sky", the bluish colour of the original
 * app's bottom menu.
 *
 * The theme is applied as a Resources.Theme overlay on top of
 * Theme.TeachersLessonPlan, so every layout uses theme attributes instead of
 * hard-coded colours.
 */
object AppSettings {

    const val MIN_FONT_SIZE = 12
    const val MAX_FONT_SIZE = 60
    const val DEFAULT_FONT_SIZE = 20
    const val DEFAULT_FONT_INDEX = 0
    const val DEFAULT_THEME_INDEX = 0

    val FONT_FAMILIES = arrayOf(
        "sans-serif",
        "serif",
        "monospace",
        "sans-serif-condensed",
        "casual"
    )
    val FONT_LABELS = intArrayOf(
        R.string.font_default,
        R.string.font_serif,
        R.string.font_mono,
        R.string.font_condensed,
        R.string.font_hand
    )

    val THEME_OVERLAYS = intArrayOf(
        R.style.ThemeOverlay_TeachersLessonPlan_Sky,
        R.style.ThemeOverlay_TeachersLessonPlan_Green,
        R.style.ThemeOverlay_TeachersLessonPlan_Rose,
        R.style.ThemeOverlay_TeachersLessonPlan_Dark
    )
    val THEME_LABELS = intArrayOf(
        R.string.theme_sky,
        R.string.theme_green,
        R.string.theme_rose,
        R.string.theme_dark
    )
    val THEME_SWATCH = intArrayOf(
        R.color.swatch_sky,
        R.color.swatch_green,
        R.color.swatch_rose,
        R.color.swatch_dark
    )
    val THEME_SWATCH_BG = intArrayOf(
        R.color.swatch_sky_bg,
        R.color.swatch_green_bg,
        R.color.swatch_rose_bg,
        R.color.swatch_dark_bg
    )

    /** Light navigation-bar icons on the bottom bar for these themes. */
    private val LIGHT_NAV = booleanArrayOf(true, true, true, false)

    private const val PREFS = "app_settings"
    private const val KEY_FONT = "font_family"
    private const val KEY_SIZE = "font_size"
    private const val KEY_THEME = "theme"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun fontIndex(context: Context): Int =
        prefs(context).getInt(KEY_FONT, DEFAULT_FONT_INDEX)
            .coerceIn(0, FONT_FAMILIES.size - 1)

    fun themeIndex(context: Context): Int =
        prefs(context).getInt(KEY_THEME, DEFAULT_THEME_INDEX)
            .coerceIn(0, THEME_OVERLAYS.size - 1)

    fun fontSize(context: Context): Int =
        prefs(context).getInt(KEY_SIZE, DEFAULT_FONT_SIZE).coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

    fun save(context: Context, fontIndex: Int, fontSize: Int, themeIndex: Int) {
        prefs(context).edit()
            .putInt(KEY_FONT, fontIndex.coerceIn(0, FONT_FAMILIES.size - 1))
            .putInt(KEY_SIZE, fontSize.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE))
            .putInt(KEY_THEME, themeIndex.coerceIn(0, THEME_OVERLAYS.size - 1))
            .apply()
    }

    /** Factor used to scale card text with the chosen text size. */
    fun textScale(context: Context): Float =
        (fontSize(context) / DEFAULT_FONT_SIZE.toFloat()).coerceIn(0.85f, 1.35f)

    fun scaledSp(context: Context, baseSp: Float): Float = baseSp * textScale(context)

    fun color(context: Context, attrRes: Int): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(attrRes, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(context, value.resourceId)
        else value.data
    }

    fun typeface(context: Context): Typeface =
        Typeface.create(FONT_FAMILIES[fontIndex(context)], Typeface.NORMAL)

    fun typeface(context: Context, style: Int): Typeface =
        Typeface.create(FONT_FAMILIES[fontIndex(context)], style)

    /** Overlays the saved colour palette on the activity theme. */
    fun applyTheme(activity: Activity) {
        activity.theme.applyStyle(THEME_OVERLAYS[themeIndex(activity)], true)
    }

    /** Light status-bar icons (ribbon is always coloured) + matching nav bar. */
    fun applyBarAppearance(activity: Activity) {
        val lightNav = LIGHT_NAV[themeIndex(activity)]
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = lightNav
        }
    }

    fun applyFonts(root: View) {
        applyTypeface(root, typeface(root.context))
    }

    private fun applyTypeface(view: View, family: Typeface) {
        if (view is TextView) {
            val style = view.typeface?.style ?: Typeface.NORMAL
            view.typeface = Typeface.create(family, style)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTypeface(view.getChildAt(i), family)
        }
    }
}
