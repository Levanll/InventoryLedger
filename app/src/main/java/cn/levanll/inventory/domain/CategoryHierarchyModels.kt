package cn.levanll.inventory.domain

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Collections

internal const val HIERARCHY_CATEGORY_LIMIT = 500
internal const val HIERARCHY_CATEGORY_READ_LIMIT = HIERARCHY_CATEGORY_LIMIT + 1
internal const val HIERARCHY_NAME_BYTES = 4096
internal const val HIERARCHY_TOTAL_NAME_BYTES = 1024 * 1024

/** Exact current category columns only, not item counts or stock information. */
internal data class ObservedHierarchyCategory(
    val id: Long,
    val parentId: Long?,
    val depth: Int,
    val sort: Int,
    val name: String
)

internal data class HierarchyPathSegment(val id: Long, val name: String)

internal data class HierarchyCategory(
    val category: ObservedHierarchyCategory,
    /** Exact raw names and IDs; never a concatenated or localized identity. */
    val path: List<HierarchyPathSegment>
)

internal sealed interface HierarchySelection {
    data class Ready(
        val selected: HierarchyCategory,
        val descendantIds: List<Long>
    ) : HierarchySelection
    data object Unavailable : HierarchySelection
}

/** A point-in-time category graph, not authorization to filter or mutate later. */
internal class CategoryHierarchy private constructor(
    val rows: List<HierarchyCategory>
) {
    fun select(id: Long): HierarchySelection {
        val row = rows.firstOrNull { it.category.id == id } ?: return HierarchySelection.Unavailable
        val ids = rows.filter { candidate -> candidate.path.any { it.id == id } }
            .map { it.category.id }
        return HierarchySelection.Ready(row, immutableHierarchyList(ids))
    }

    companion object {
        fun fromObserved(observed: List<ObservedHierarchyCategory>): CategoryHierarchyObservation {
            if (observed.size > HIERARCHY_CATEGORY_LIMIT) return CategoryHierarchyObservation.TooMany
            val byId = HashMap<Long, ObservedHierarchyCategory>()
            var totalNameBytes = 0
            for (row in observed) {
                if (row.id <= 0 || row.depth !in 1..3 || byId.put(row.id, row) != null ||
                    (row.parentId != null && row.parentId <= 0L)) return CategoryHierarchyObservation.Unsupported
                val bytes = hierarchyNameByteCount(row.name) ?: return CategoryHierarchyObservation.Unsupported
                if (bytes > HIERARCHY_TOTAL_NAME_BYTES - totalNameBytes) return CategoryHierarchyObservation.TooMuchText
                totalNameBytes += bytes
            }
            // Depth must decrease exactly along every parent edge. This also
            // excludes self-links and every cycle, even without a reachable root.
            for (row in observed) {
                if (row.parentId == null) {
                    if (row.depth != 1) return CategoryHierarchyObservation.Unsupported
                } else {
                    val parent = byId[row.parentId] ?: return CategoryHierarchyObservation.Unsupported
                    if (row.depth != parent.depth + 1) return CategoryHierarchyObservation.Unsupported
                }
            }
            val children = observed.groupBy { it.parentId }
            val ordered = ArrayList<HierarchyCategory>(observed.size)
            fun visit(parentId: Long?, parentPath: List<HierarchyPathSegment>) {
                val siblings = children[parentId].orEmpty()
                    .sortedWith(compareBy<ObservedHierarchyCategory> { it.sort }.thenBy { it.id })
                for (row in siblings) {
                    val path = immutableHierarchyList(parentPath + HierarchyPathSegment(row.id, row.name))
                    ordered += HierarchyCategory(row, path)
                    visit(row.id, path)
                }
            }
            // All edges were validated; maximum path depth is three.
            visit(null, emptyList())
            if (ordered.size != observed.size) return CategoryHierarchyObservation.Unsupported
            return CategoryHierarchyObservation.Ready(CategoryHierarchy(immutableHierarchyList(ordered)))
        }
    }
}

internal sealed interface CategoryHierarchyObservation {
    data class Ready(val hierarchy: CategoryHierarchy) : CategoryHierarchyObservation
    data object TooMany : CategoryHierarchyObservation
    data object TooMuchText : CategoryHierarchyObservation
    data object Unsupported : CategoryHierarchyObservation
    data object ReadFailed : CategoryHierarchyObservation
}

private fun <T> immutableHierarchyList(rows: List<T>): List<T> =
    Collections.unmodifiableList(ArrayList(rows))

/** Strict UTF-8, no NUL or blank category names; no trimming/normalization. */
internal fun hierarchyDecodedName(bytes: ByteArray): String? {
    if (bytes.size !in 1..HIERARCHY_NAME_BYTES) return null
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
            .takeUnless { it.isBlank() || '\u0000' in it }
    } catch (_: CharacterCodingException) {
        null
    }
}

private fun hierarchyNameByteCount(value: String): Int? {
    // One UTF-16 code unit needs at least one UTF-8 byte in valid input.
    if (value.length !in 1..HIERARCHY_NAME_BYTES || value.isBlank() || '\u0000' in value) return null
    return try {
        Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(value)).remaining().takeIf { it <= HIERARCHY_NAME_BYTES }
    } catch (_: CharacterCodingException) {
        null
    }
}
