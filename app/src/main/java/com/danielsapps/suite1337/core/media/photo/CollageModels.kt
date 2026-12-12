package com.danielsapps.suite1337.core.media.photo

import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.sqrt

enum class CollageAspectRatio(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String,
    val widthRatio: Float,
    val heightRatio: Float
) {
    RATIO_1_1(R.string.collage_ratio_1_1, "1:1 Square", 1f, 1f),
    RATIO_4_5(R.string.collage_ratio_4_5, "4:5 Portrait", 4f, 5f),
    RATIO_9_16(R.string.collage_ratio_9_16, "9:16 Story", 9f, 16f),
    RATIO_16_9(R.string.collage_ratio_16_9, "16:9 Wide", 16f, 9f),
    RATIO_3_2(R.string.collage_ratio_3_2, "3:2 Classic", 3f, 2f);

    val aspect: Float get() = widthRatio / heightRatio
}

enum class CollageLayoutCategory(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    GRID(R.string.collage_cat_grid, "Grid"),
    SPLIT(R.string.collage_cat_split, "Split"),
    BENTO(R.string.collage_cat_bento, "Bento / Magazine"),
    FILMSTRIP(R.string.collage_cat_filmstrip, "Filmstrip")
}

data class CollageCellSpec(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0.01f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.01f)
}

data class CollageTemplate(
    val id: String,
    val name: String,
    val category: CollageLayoutCategory,
    val photoCount: Int,
    val cells: List<CollageCellSpec>,
    @param:StringRes @get:StringRes val nameRes: Int
)

enum class CollageBackgroundType(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    SOLID(R.string.collage_bg_solid, "Solid Color"),
    GRADIENT(R.string.collage_bg_gradient, "Gradient"),
    BLURRED_PHOTO(R.string.collage_bg_blurred, "Blurred Photo")
}

data class CollageCellState(
    val uriString: String,
    val panX: Float = 0f, // -1f..1f fraction of overflow/cell
    val panY: Float = 0f,
    val zoom: Float = 1f, // 1f..4f
    val rotationDeg: Float = 0f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("uriString", uriString)
        put("panX", panX.toDouble())
        put("panY", panY.toDouble())
        put("zoom", zoom.toDouble())
        put("rotationDeg", rotationDeg.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject): CollageCellState = CollageCellState(
            uriString = obj.optString("uriString", ""),
            panX = obj.optDouble("panX", 0.0).toFloat(),
            panY = obj.optDouble("panY", 0.0).toFloat(),
            zoom = obj.optDouble("zoom", 1.0).toFloat(),
            rotationDeg = obj.optDouble("rotationDeg", 0.0).toFloat()
        )
    }
}

data class CollageProject(
    val templateId: String,
    val aspectRatio: CollageAspectRatio = CollageAspectRatio.RATIO_1_1,
    val outerBorderFraction: Float = 0.03f,  // 0f..0.12f
    val cellSpacingFraction: Float = 0.02f,  // 0f..0.08f
    val cornerRadiusFraction: Float = 0.03f, // 0f..0.15f
    val backgroundType: CollageBackgroundType = CollageBackgroundType.SOLID,
    val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
    val backgroundSecondaryColorArgb: Int = 0xFF1C2541.toInt(),
    val cells: List<CollageCellState> = emptyList(),
    val outputLongSidePx: Int = 2400
) {
    fun resolveTemplate(): CollageTemplate {
        val count = cells.size.coerceIn(2, 10)
        val templates = CollageTemplateCatalog.templatesForCount(count)
        return templates.firstOrNull { it.id == templateId } ?: templates.first()
    }

    fun toJson(): String = JSONObject().apply {
        put("templateId", templateId)
        put("aspectRatio", aspectRatio.name)
        put("outerBorderFraction", outerBorderFraction.toDouble())
        put("cellSpacingFraction", cellSpacingFraction.toDouble())
        put("cornerRadiusFraction", cornerRadiusFraction.toDouble())
        put("backgroundType", backgroundType.name)
        put("backgroundColorArgb", backgroundColorArgb)
        put("backgroundSecondaryColorArgb", backgroundSecondaryColorArgb)
        put("outputLongSidePx", outputLongSidePx)
        val arr = JSONArray()
        cells.forEach { arr.put(it.toJson()) }
        put("cells", arr)
    }.toString()

    companion object {
        fun createDefault(uris: List<Uri>): CollageProject {
            val capped = uris.take(10)
            val templates = CollageTemplateCatalog.templatesForCount(capped.size.coerceIn(2, 10))
            return CollageProject(
                templateId = templates.first().id,
                cells = capped.map { CollageCellState(uriString = it.toString()) }
            )
        }

        fun fromJson(json: String): CollageProject {
            val o = JSONObject(json)
            val arr = o.optJSONArray("cells") ?: JSONArray()
            val cells = buildList {
                for (i in 0 until arr.length()) {
                    add(CollageCellState.fromJson(arr.getJSONObject(i)))
                }
            }
            return CollageProject(
                templateId = o.optString("templateId", "grid_default"),
                aspectRatio = runCatching { CollageAspectRatio.valueOf(o.optString("aspectRatio")) }
                    .getOrDefault(CollageAspectRatio.RATIO_1_1),
                outerBorderFraction = o.optDouble("outerBorderFraction", 0.03).toFloat(),
                cellSpacingFraction = o.optDouble("cellSpacingFraction", 0.02).toFloat(),
                cornerRadiusFraction = o.optDouble("cornerRadiusFraction", 0.03).toFloat(),
                backgroundType = runCatching { CollageBackgroundType.valueOf(o.optString("backgroundType")) }
                    .getOrDefault(CollageBackgroundType.SOLID),
                backgroundColorArgb = o.optInt("backgroundColorArgb", 0xFFFFFFFF.toInt()),
                backgroundSecondaryColorArgb = o.optInt("backgroundSecondaryColorArgb", 0xFF1C2541.toInt()),
                cells = cells,
                outputLongSidePx = o.optInt("outputLongSidePx", 2400)
            )
        }
    }
}

/**
 * Generates responsive Grid, Split, Bento/Magazine, and Filmstrip collage templates for
 * any photo count from 2 through 10. All cell rectangles strictly partition `[0f..1f] × [0f..1f]`.
 */
object CollageTemplateCatalog {

    fun templatesForCount(rawCount: Int): List<CollageTemplate> {
        val n = rawCount.coerceIn(2, 10)
        val list = mutableListOf<CollageTemplate>()

        // 1. Balanced Grid
        list += buildBalancedGrid(n)

        // 2. Vertical Split / Horizontal Split
        list += buildVerticalSplit(n)
        list += buildHorizontalSplit(n)

        // 3. Bento / Magazine Hero Left & Hero Top
        list += buildBentoHeroLeft(n)
        list += buildBentoHeroTop(n)

        // 4. Filmstrip (Horizontal & Vertical)
        list += buildFilmstripHorizontal(n)
        list += buildFilmstripVertical(n)

        return list.distinctBy { it.id }
    }

    private fun buildBalancedGrid(n: Int): CollageTemplate {
        val cols = ceil(sqrt(n.toDouble())).toInt().coerceAtLeast(2)
        val rows = ceil(n.toDouble() / cols.toDouble()).toInt().coerceAtLeast(1)
        val cells = mutableListOf<CollageCellSpec>()
        var remaining = n
        for (r in 0 until rows) {
            val rowCount = if (r == rows - 1) remaining else minOf(cols, remaining)
            remaining -= rowCount
            val top = r.toFloat() / rows
            val bottom = (r + 1).toFloat() / rows
            for (c in 0 until rowCount) {
                cells += CollageCellSpec(
                    left = c.toFloat() / rowCount,
                    top = top,
                    right = (c + 1).toFloat() / rowCount,
                    bottom = bottom
                )
            }
        }
        return CollageTemplate(
            "grid_balanced_$n",
            "Balanced Grid",
            CollageLayoutCategory.GRID,
            n,
            cells,
            R.string.collage_tpl_balanced_grid
        )
    }

    private fun buildVerticalSplit(n: Int): CollageTemplate {
        if (n == 2) {
            return CollageTemplate(
                "split_v_2",
                "Side by Side",
                CollageLayoutCategory.SPLIT,
                2,
                listOf(CollageCellSpec(0f, 0f, 0.5f, 1f), CollageCellSpec(0.5f, 0f, 1f, 1f)),
                R.string.collage_tpl_side_by_side
            )
        }
        val leftCount = n / 2
        val rightCount = n - leftCount
        val cells = buildList {
            for (i in 0 until leftCount) {
                add(CollageCellSpec(0f, i.toFloat() / leftCount, 0.5f, (i + 1).toFloat() / leftCount))
            }
            for (i in 0 until rightCount) {
                add(CollageCellSpec(0.5f, i.toFloat() / rightCount, 1f, (i + 1).toFloat() / rightCount))
            }
        }
        return CollageTemplate(
            "split_v_$n",
            "2-Column Split",
            CollageLayoutCategory.SPLIT,
            n,
            cells,
            R.string.collage_tpl_2col_split
        )
    }

    private fun buildHorizontalSplit(n: Int): CollageTemplate {
        if (n == 2) {
            return CollageTemplate(
                "split_h_2",
                "Top & Bottom",
                CollageLayoutCategory.SPLIT,
                2,
                listOf(CollageCellSpec(0f, 0f, 1f, 0.5f), CollageCellSpec(0f, 0.5f, 1f, 1f)),
                R.string.collage_tpl_top_bottom
            )
        }
        val topCount = n / 2
        val bottomCount = n - topCount
        val cells = buildList {
            for (i in 0 until topCount) {
                add(CollageCellSpec(i.toFloat() / topCount, 0f, (i + 1).toFloat() / topCount, 0.5f))
            }
            for (i in 0 until bottomCount) {
                add(CollageCellSpec(i.toFloat() / bottomCount, 0.5f, (i + 1).toFloat() / bottomCount, 1f))
            }
        }
        return CollageTemplate(
            "split_h_$n",
            "2-Row Split",
            CollageLayoutCategory.SPLIT,
            n,
            cells,
            R.string.collage_tpl_2row_split
        )
    }

    private fun buildBentoHeroLeft(n: Int): CollageTemplate {
        val cells = mutableListOf<CollageCellSpec>()
        val splitX = if (n <= 4) 0.58f else 0.52f
        cells += CollageCellSpec(0f, 0f, splitX, 1f)
        val rest = n - 1
        if (rest <= 4) {
            for (i in 0 until rest) {
                cells += CollageCellSpec(splitX, i.toFloat() / rest, 1f, (i + 1).toFloat() / rest)
            }
        } else {
            val cols = 2
            val rows = ceil(rest / 2.0).toInt()
            var rem = rest
            val rightW = 1f - splitX
            for (r in 0 until rows) {
                val rc = minOf(cols, rem)
                rem -= rc
                val t = r.toFloat() / rows
                val b = (r + 1).toFloat() / rows
                for (c in 0 until rc) {
                    cells += CollageCellSpec(
                        left = splitX + (c.toFloat() / rc) * rightW,
                        top = t,
                        right = splitX + ((c + 1).toFloat() / rc) * rightW,
                        bottom = b
                    )
                }
            }
        }
        return CollageTemplate(
            "bento_hero_left_$n",
            "Magazine Left",
            CollageLayoutCategory.BENTO,
            n,
            cells,
            R.string.collage_tpl_mag_left
        )
    }

    private fun buildBentoHeroTop(n: Int): CollageTemplate {
        val cells = mutableListOf<CollageCellSpec>()
        val splitY = if (n <= 4) 0.60f else 0.50f
        cells += CollageCellSpec(0f, 0f, 1f, splitY)
        val rest = n - 1
        if (rest <= 4) {
            for (i in 0 until rest) {
                cells += CollageCellSpec(i.toFloat() / rest, splitY, (i + 1).toFloat() / rest, 1f)
            }
        } else {
            val rows = 2
            val cols = ceil(rest / 2.0).toInt()
            var rem = rest
            val botH = 1f - splitY
            for (r in 0 until rows) {
                val rc = if (r == rows - 1) rem else minOf(cols, rem)
                rem -= rc
                val t = splitY + (r.toFloat() / rows) * botH
                val b = splitY + ((r + 1).toFloat() / rows) * botH
                for (c in 0 until rc) {
                    cells += CollageCellSpec(
                        left = c.toFloat() / rc,
                        top = t,
                        right = (c + 1).toFloat() / rc,
                        bottom = b
                    )
                }
            }
        }
        return CollageTemplate(
            "bento_hero_top_$n",
            "Hero Banner",
            CollageLayoutCategory.BENTO,
            n,
            cells,
            R.string.collage_tpl_hero_banner
        )
    }

    private fun buildFilmstripHorizontal(n: Int): CollageTemplate {
        val cells = List(n) { i ->
            CollageCellSpec(i.toFloat() / n, 0f, (i + 1).toFloat() / n, 1f)
        }
        return CollageTemplate(
            "filmstrip_h_$n",
            "Filmstrip Row",
            CollageLayoutCategory.FILMSTRIP,
            n,
            cells,
            R.string.collage_tpl_film_row
        )
    }

    private fun buildFilmstripVertical(n: Int): CollageTemplate {
        val cells = List(n) { i ->
            CollageCellSpec(0f, i.toFloat() / n, 1f, (i + 1).toFloat() / n)
        }
        return CollageTemplate(
            "filmstrip_v_$n",
            "Filmstrip Stack",
            CollageLayoutCategory.FILMSTRIP,
            n,
            cells,
            R.string.collage_tpl_film_stack
        )
    }
}
