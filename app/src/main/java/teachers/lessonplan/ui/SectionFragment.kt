package teachers.lessonplan.ui

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import org.json.JSONArray
import org.json.JSONObject
import teachers.lessonplan.MainActivity
import teachers.lessonplan.R
import teachers.lessonplan.ads.AdsManager
import teachers.lessonplan.data.ConfigRepository
import teachers.lessonplan.data.ImageLoader
import teachers.lessonplan.databinding.FragmentSectionBinding
import teachers.lessonplan.databinding.ItemCardRowBinding
import teachers.lessonplan.databinding.ItemCardTextBinding
import teachers.lessonplan.databinding.ItemCardTileBinding
import teachers.lessonplan.util.AppSettings
import teachers.lessonplan.util.dp
import com.google.android.material.R as MaterialR

/**
 * Generic screen driven by one section of config/app_config.json.
 *
 * Sections can be a 2-column or 1-column card list (with or without images),
 * and can request a native ad at the top or bottom.
 */
class SectionFragment : Fragment() {

    private var _binding: FragmentSectionBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSectionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext()
        val sectionId = requireArguments().getString(ARG_SECTION_ID).orEmpty()
        val section = ConfigRepository.section(context, sectionId)

        if (section == null) {
            binding.emptyText.visibility = View.VISIBLE
            binding.bannerCard.visibility = View.GONE
            binding.description.visibility = View.GONE
            return
        }

        // --- banner -------------------------------------------------------
        val bannerImage = section.optString("bannerImage").trim()
        val bannerTitle = section.optString("bannerTitle")
        if (bannerImage.isNotBlank() || bannerTitle.isNotBlank()) {
            binding.bannerCard.visibility = View.VISIBLE
            if (bannerImage.isNotBlank()) {
                binding.bannerImage.visibility = View.VISIBLE
                ImageLoader.load(binding.bannerImage, bannerImage)
            } else {
                binding.bannerImage.visibility = View.GONE
            }
            if (bannerTitle.isNotBlank()) {
                binding.bannerTitle.visibility = View.VISIBLE
                binding.bannerTitle.text = bannerTitle
                binding.bannerTitle.textSize = AppSettings.scaledSp(context, 17f)
                val bg = try {
                    Color.parseColor(section.optString("bannerColor", ""))
                } catch (_: Exception) {
                    AppSettings.color(context, MaterialR.attr.colorPrimary)
                }
                binding.bannerTitle.setBackgroundColor(bg)
            } else {
                binding.bannerTitle.visibility = View.GONE
            }
        } else {
            binding.bannerCard.visibility = View.GONE
        }

        // --- description --------------------------------------------------
        val description = section.optString("description")
        if (description.isNotBlank()) {
            binding.description.visibility = View.VISIBLE
            binding.description.text = description
            binding.description.textSize = AppSettings.scaledSp(context, 14f)
        } else {
            binding.description.visibility = View.GONE
        }

        // --- items --------------------------------------------------------
        val items = section.optJSONArray("items") ?: JSONArray()
        val columns = section.optInt("columns", 1).coerceAtLeast(1)
        binding.itemsContainer.removeAllViews()
        if (items.length() == 0) {
            binding.emptyText.visibility = View.VISIBLE
        } else {
            binding.emptyText.visibility = View.GONE
            if (columns >= 2) {
                buildGrid(items, columns)
            } else {
                buildList(items)
            }
        }

        // --- native ad (buy / download screens) ---------------------------
        if (section.optBoolean("nativeAd", false)) {
            val position = section.optString("nativeAdPosition", "bottom")
            val container = if (position == "top") binding.adTop else binding.adBottom
            AdsManager.loadNativeAd(context, container)
        }
    }

    private fun buildGrid(items: JSONArray, columns: Int) {
        val context = requireContext()
        val inflater = layoutInflater
        val scale = AppSettings.textScale(context)
        val container = binding.itemsContainer
        var row: LinearLayout? = null
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (i % columns == 0) {
                row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    isBaselineAligned = false
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                container.addView(row)
            }
            val tile = ItemCardTileBinding.inflate(inflater, row, false)
            val image = item.optString("image")
            if (image.isNotBlank()) {
                ImageLoader.load(tile.itemImage, image)
            } else {
                tile.itemImage.setImageDrawable(null)
            }
            tile.itemTitle.text = item.optString("title")
            tile.itemTitle.textSize = 13f * scale
            val subtitle = item.optString("subtitle")
            tile.itemSubtitle.text = subtitle
            tile.itemSubtitle.textSize = 11f * scale
            if (subtitle.isBlank()) tile.itemSubtitle.visibility = View.INVISIBLE
            tile.root.setOnClickListener {
                (activity as? MainActivity)?.onItemClick(item)
            }
            val params = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(context.dp(5), context.dp(5), context.dp(5), context.dp(5))
            }
            row?.addView(tile.root, params)
        }
        // Keep the last card half-width when the number of items is odd.
        while (row != null && row.childCount < columns) {
            row.addView(
                View(context),
                LinearLayout.LayoutParams(0, 1, 1f)
            )
        }
    }

    private fun buildList(items: JSONArray) {
        val context = requireContext()
        val inflater = layoutInflater
        val scale = AppSettings.textScale(context)
        val container = binding.itemsContainer
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val image = item.optString("image")
            val title = item.optString("title")
            val subtitle = item.optString("subtitle")
            val root: View
            if (image.isNotBlank()) {
                val row = ItemCardRowBinding.inflate(inflater, container, false)
                ImageLoader.load(row.itemImage, image)
                row.itemTitle.text = title
                row.itemTitle.textSize = 16f * scale
                row.itemSubtitle.text = subtitle
                row.itemSubtitle.textSize = 13f * scale
                if (subtitle.isBlank()) row.itemSubtitle.visibility = View.GONE
                row.root.setOnClickListener {
                    (activity as? MainActivity)?.onItemClick(item)
                }
                root = row.root
            } else {
                val text = ItemCardTextBinding.inflate(inflater, container, false)
                text.itemTitle.text = title
                text.itemTitle.textSize = 19f * scale
                text.itemSubtitle.text = subtitle
                text.itemSubtitle.textSize = 15f * scale
                if (subtitle.isBlank()) text.itemSubtitle.visibility = View.GONE
                text.root.setOnClickListener {
                    (activity as? MainActivity)?.onItemClick(item)
                }
                root = text.root
            }
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(10) }
            container.addView(root, params)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding?.let {
            AdsManager.destroyNativeAd(it.adTop)
            AdsManager.destroyNativeAd(it.adBottom)
        }
        _binding = null
    }

    companion object {
        private const val ARG_SECTION_ID = "section_id"

        fun newInstance(sectionId: String): SectionFragment = SectionFragment().apply {
            arguments = Bundle().apply { putString(ARG_SECTION_ID, sectionId) }
        }
    }
}
