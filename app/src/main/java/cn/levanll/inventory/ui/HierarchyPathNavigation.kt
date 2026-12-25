package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.HierarchyPathSegment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val ORDINARY_SCALARS = 128
private const val ORDINARY_HARD_BREAKS = 8
internal const val HIERARCHY_PATH_CHUNK_SCALARS = 32
private const val MAX_NAME_SCALARS = 4096
internal const val MAX_HIERARCHY_PATH_CHUNKS = 768

internal enum class HierarchyPathVariant { DISPLAY, RAW, RAW_FALLBACK }
internal data class HierarchyPathChunk(
    val level: Int, val categoryId: Long, val variant: HierarchyPathVariant,
    val index: Int, val total: Int, val text: String
) {
    val key: String get() = "$level.$categoryId.${variant.name}.$index"
}

internal data class HierarchyPathDisplaySegment(
    val segment: HierarchyPathSegment,
    val variants: List<Pair<HierarchyPathVariant, String>>
)

/** Single bounded display projection used by ordinary classification and
 * actual rendering, including the raw-only fallback for an oversized future
 * translation. Such a fallback deliberately uses the bounded details view.
 */
internal fun hierarchyPathDisplayProjection(
    path: List<HierarchyPathSegment>, localize: (String) -> String
): List<HierarchyPathDisplaySegment> = path.map { segment ->
    val localized = localize(segment.name)
    val variants = when {
        localized == segment.name -> listOf(HierarchyPathVariant.DISPLAY to segment.name)
        localized.codePointCount(0, localized.length) > MAX_NAME_SCALARS ->
            listOf(HierarchyPathVariant.RAW_FALLBACK to segment.name)
        else -> listOf(HierarchyPathVariant.DISPLAY to localized, HierarchyPathVariant.RAW to segment.name)
    }
    HierarchyPathDisplaySegment(segment, variants)
}

private fun Char.hardBreak(): Boolean =
    this == '\r' || this == '\n' || this == '\u000b' || this == '\u000c' ||
        this == '\u0085' || this == '\u2028' || this == '\u2029'

/** Only a small ordinary path may be laid out as one row. Count both raw
 * and translated display variants, and count CRLF conservatively as two.
 */
internal fun ordinaryHierarchyPath(path: List<HierarchyPathSegment>, localize: (String) -> String): Boolean =
    path.size in 1..3 && ordinaryHierarchyProjection(hierarchyPathDisplayProjection(path, localize))

internal fun ordinaryHierarchyProjection(projection: List<HierarchyPathDisplaySegment>): Boolean {
    if (projection.size !in 1..3) return false
    var scalars = 0
    var breaks = 0
    for (display in projection) {
        for ((variant, value) in display.variants) {
            if (variant == HierarchyPathVariant.RAW_FALLBACK) return false
            scalars += value.codePointCount(0, value.length)
            breaks += value.count { it.hardBreak() }
            if (scalars > ORDINARY_SCALARS || breaks > ORDINARY_HARD_BREAKS) return false
        }
    }
    return true
}

/** Presentation fragments only. The raw sequence is untouched: no trim,
 * normalization, dropped line breaks or surrogate-pair split. Separate text
 * items do not promise contiguous grapheme shaping across a boundary.
 */
internal fun hierarchyPathFragments(value: String): List<String> {
    require(value.codePointCount(0, value.length) <= MAX_NAME_SCALARS)
    val result = ArrayList<String>()
    var start = 0
    var remaining = value.codePointCount(0, value.length)
    while (remaining > 0) {
        val take = minOf(remaining, HIERARCHY_PATH_CHUNK_SCALARS)
        val end = value.offsetByCodePoints(start, take)
        result += value.substring(start, end)
        start = end
        remaining -= take
    }
    return result
}

/** At most one current details path, not a graph-wide flattened path list.
 * Three levels, two variants, ceil(4096 scalars / 32) each.
 */
internal fun hierarchyDetailsChunks(path: List<HierarchyPathSegment>, localize: (String) -> String): List<HierarchyPathChunk> {
    require(path.size in 1..3)
    val chunks = ArrayList<HierarchyPathChunk>()
    for ((index, display) in hierarchyPathDisplayProjection(path, localize).withIndex()) {
        val segment = display.segment
        for ((variant, value) in display.variants) {
            val parts = hierarchyPathFragments(value)
            for ((part, text) in parts.withIndex()) {
                chunks += HierarchyPathChunk(index + 1, segment.id, variant, part + 1, parts.size, text)
            }
        }
    }
    check(chunks.size <= MAX_HIERARCHY_PATH_CHUNKS)
    return chunks
}

internal sealed interface HierarchyPathDetails {
    class GraphRow(val entry: HierarchyPickerRowEntry) : HierarchyPathDetails
    class Historical(val selection: HierarchyFilterSelection) : HierarchyPathDetails
}

internal sealed interface HierarchyPathPage {
    class Categories : HierarchyPathPage
    class Details(val content: HierarchyPathDetails) : HierarchyPathPage
    class Processing(val previous: HierarchyPathPage) : HierarchyPathPage
}

/** Local navigation only, Main-confined and scoped to one exact controller
 * phase. The existing picker still owns every query, actual filter action
 * and whole-request Close; local Back never closes the picker.
 */
internal class HierarchyPathNavigation(
    private val phase: HierarchyPickerState.Owned,
    private val currentPhase: (HierarchyPickerState.Owned) -> Boolean
) {
    private val _page = MutableStateFlow<HierarchyPathPage>(HierarchyPathPage.Categories())
    val page = _page.asStateFlow()
    private var disposed = false

    fun dispose() { disposed = true }

    private fun matches(expected: HierarchyPathPage): Boolean =
        !disposed && _page.value === expected

    private fun owns(expected: HierarchyPathPage): Boolean =
        matches(expected) && currentPhase(phase) && matches(expected)

    private fun canonical(entry: HierarchyPickerRowEntry): Boolean {
        if (phase !== entry.displayed) return false
        val graph = (entry.displayed.observation as? CategoryHierarchyObservation.Ready)?.hierarchy ?: return false
        val id = entry.row.category.id
        return id > 0L && graph.rows.singleOrNull { it.category.id == id } === entry.row
    }

    fun viewRow(expected: HierarchyPathPage.Categories, entry: HierarchyPickerRowEntry): Boolean {
        if (!canonical(entry) || !owns(expected)) return false
        val next = HierarchyPathPage.Details(HierarchyPathDetails.GraphRow(entry))
        _page.value = next
        return owns(next)
    }

    fun viewHistorical(expected: HierarchyPathPage.Categories): Boolean {
        val selected = phase.request.entry.displayed.hierarchySelection ?: return false
        if (!owns(expected)) return false
        val next = HierarchyPathPage.Details(HierarchyPathDetails.Historical(selected))
        _page.value = next
        return owns(next)
    }

    fun back(expected: HierarchyPathPage.Details): Boolean {
        if (!owns(expected)) return false
        // A new list, not the previous list's admission. An old Back cannot
        // close a different details view, even for the same category.
        val next = HierarchyPathPage.Categories()
        _page.value = next
        return owns(next)
    }

    fun chooseList(
        expected: HierarchyPathPage.Categories, entry: HierarchyPickerRowEntry,
        choose: (HierarchyPickerRowEntry) -> Unit
    ): Boolean = canonical(entry) && consume(expected) { choose(entry) }

    fun chooseDetails(
        expected: HierarchyPathPage.Details, choose: (HierarchyPickerRowEntry) -> Unit
    ): Boolean {
        val entry = (expected.content as? HierarchyPathDetails.GraphRow)?.entry ?: return false
        return canonical(entry) && consume(expected) { choose(entry) }
    }

    fun clear(expected: HierarchyPathPage.Categories, clear: (HierarchyPickerState.Owned) -> Unit): Boolean =
        phase.request.entry.displayed.hierarchySelection != null && consume(expected) { clear(phase) }

    fun retry(expected: HierarchyPathPage.Categories, retry: (HierarchyPickerState.Terminal) -> Unit): Boolean {
        val terminal = phase as? HierarchyPickerState.Terminal ?: return false
        if (terminal.observation is CategoryHierarchyObservation.Ready) return false
        return consume(expected) { retry(terminal) }
    }

    private fun consume(expected: HierarchyPathPage, action: () -> Unit): Boolean {
        if (!owns(expected)) return false
        // Invalidate the old local page before invoking the controller. A
        // synchronous observer cannot consume the same page again.
        val pending = HierarchyPathPage.Processing(expected)
        _page.value = pending
        if (!owns(pending)) return false
        try {
            action()
            return true
        } finally {
            // A refused controller callback may leave the same phase open.
            // Only that exact pending owner may re-enable a FRESH local page.
            if (owns(pending)) {
                val fresh = when (expected) {
                    is HierarchyPathPage.Categories -> HierarchyPathPage.Categories()
                    is HierarchyPathPage.Details -> HierarchyPathPage.Details(expected.content)
                    is HierarchyPathPage.Processing -> error("unreachable")
                }
                _page.value = fresh
            }
        }
    }
}
