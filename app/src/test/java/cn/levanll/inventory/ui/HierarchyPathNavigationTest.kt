package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.CategoryHierarchy
import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.HierarchyPathSegment
import cn.levanll.inventory.domain.ObservedHierarchyCategory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.junit.Assert.*
import org.junit.Test

class HierarchyPathNavigationTest {
    private fun graph(): CategoryHierarchyObservation.Ready = CategoryHierarchy.fromObserved(listOf(
        ObservedHierarchyCategory(1L, null, 1, 1, "QA/A"),
        ObservedHierarchyCategory(2L, 1L, 2, 1, "Same"),
        ObservedHierarchyCategory(3L, null, 1, 2, "QA/B"),
        ObservedHierarchyCategory(4L, 3L, 2, 1, "Same")
    )) as CategoryHierarchyObservation.Ready

    private fun phase(selected: Boolean = false, observation: CategoryHierarchyObservation = graph()): HierarchyPickerState.Terminal {
        val choice = if (selected) HierarchyFilterSelection.from(graph().hierarchy.rows.first()) else null
        return HierarchyPickerState.Terminal(
            HierarchyPickerRequest(HierarchyPickerEntry(InventoryUiState(hierarchySelection = choice), Any()), { true }, Any()),
            observation
        )
    }
    private fun row(phase: HierarchyPickerState.Terminal, id: Long): HierarchyPickerRowEntry {
        val g = (phase.observation as CategoryHierarchyObservation.Ready).hierarchy
        return requireNotNull(hierarchyPickerRowForRendered(phase, g.rows.single { it.category.id == id }))
    }
    private fun categories(nav: HierarchyPathNavigation) = nav.page.value as HierarchyPathPage.Categories
    private fun details(nav: HierarchyPathNavigation) = nav.page.value as HierarchyPathPage.Details

    @Test fun ordinaryBoundCountsDisplayAndRawScalarsAndAllHardBreaks() {
        val short = listOf(HierarchyPathSegment(1L, "QA/A"), HierarchyPathSegment(2L, "食品"))
        assertTrue(ordinaryHierarchyPath(short) { if (it == "食品") "Food" else it })
        assertTrue(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, "x".repeat(128)))) { it })
        assertFalse(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, "x".repeat(129)))) { it })
        assertFalse(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, "x".repeat(65)))) { "y".repeat(65) })
        for (hard in listOf('\r', '\n', '\u000b', '\u000c', '\u0085', '\u2028', '\u2029')) {
            assertTrue(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, "x" + hard.toString().repeat(8)))) { it })
            assertFalse(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, "x" + hard.toString().repeat(9)))) { it })
        }
        assertFalse(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, ("x\r\n").repeat(5)))) { it })
        assertTrue(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, "😀".repeat(128)))) { it })
        assertFalse(ordinaryHierarchyPath(listOf(HierarchyPathSegment(1L, "😀".repeat(129)))) { it })
    }

    @Test fun threeMaximalMultilineRawSegmentsHaveExactBoundedFragmentsAndNoLostBytes() {
        val path = listOf("R\n".repeat(2048), "M\n".repeat(2048), "L\n".repeat(2048))
            .mapIndexed { i, name -> HierarchyPathSegment(i + 1L, name) }
        assertTrue(path.all { it.name.toByteArray(Charsets.UTF_8).size == 4096 })
        assertFalse(ordinaryHierarchyPath(path) { it })
        val chunks = hierarchyDetailsChunks(path) { it }
        assertEquals(384, chunks.size)
        assertTrue(chunks.size <= MAX_HIERARCHY_PATH_CHUNKS)
        assertEquals(chunks.size, chunks.map { it.key }.toSet().size)
        for ((i, segment) in path.withIndex()) {
            val parts = chunks.filter { it.level == i + 1 }
            assertEquals((1..128).toList(), parts.map { it.index })
            assertTrue(parts.all { it.categoryId == segment.id && it.total == 128 &&
                it.variant == HierarchyPathVariant.DISPLAY &&
                it.text.codePointCount(0, it.text.length) in 1..HIERARCHY_PATH_CHUNK_SCALARS })
            val joined = parts.joinToString("") { it.text }
            assertEquals(segment.name, joined)
            assertArrayEquals(segment.name.toByteArray(Charsets.UTF_8), joined.toByteArray(Charsets.UTF_8))
        }
    }

    @Test fun supplementaryCombiningWhitespaceAndSeparateLocalizedVariantsPreserveSourceExactly() {
        val values = listOf("😀".repeat(1024), "a".repeat(31) + "😀\u0301\r\n\u0085\u2028\u2029",
            "x\r\n".repeat(30), "a\u0301".repeat(100))
        for (value in values) {
            val parts = hierarchyPathFragments(value)
            assertTrue(parts.all { it.isNotEmpty() && it.codePointCount(0, it.length) <= HIERARCHY_PATH_CHUNK_SCALARS })
            assertTrue(parts.none { Character.isLowSurrogate(it.first()) || Character.isHighSurrogate(it.last()) })
            assertEquals(value, parts.joinToString(""))
            assertArrayEquals(value.toByteArray(Charsets.UTF_8), parts.joinToString("").toByteArray(Charsets.UTF_8))
        }
        val path = listOf(HierarchyPathSegment(1L, "食品"))
        val chunks = hierarchyDetailsChunks(path) { "Food" }
        assertEquals(listOf(HierarchyPathVariant.DISPLAY, HierarchyPathVariant.RAW), chunks.map { it.variant })
        assertEquals(listOf("Food", "食品"), chunks.map { it.text })
        val maximal = (1L..3L).map { HierarchyPathSegment(it, "a".repeat(4096)) }
        val all = hierarchyDetailsChunks(maximal) { "b".repeat(4096) }
        assertEquals(MAX_HIERARCHY_PATH_CHUNKS, all.size)
        assertEquals(all.size, all.map { it.key }.toSet().size)
        val futureOversizedTranslation = hierarchyDetailsChunks(path) { "y".repeat(4097) }
        assertEquals(listOf("食品"), futureOversizedTranslation.map { it.text })
    }

    @Test fun oversizedLocalizationNeverPassesOrdinaryRendererAndUsesExactBoundedRawFallback() {
        val path = listOf(HierarchyPathSegment(1L, "食品"))
        val oversized = "y".repeat(4097)
        var calls = 0
        val projection = hierarchyPathDisplayProjection(path) { calls++; oversized }
        assertEquals(1, calls)
        assertFalse(ordinaryHierarchyProjection(projection))
        assertFalse(ordinaryHierarchyPath(path) { oversized })
        assertEquals(listOf(HierarchyPathVariant.RAW_FALLBACK to "食品"), projection.single().variants)
        val details = hierarchyDetailsChunks(path) { oversized }
        assertEquals(listOf(HierarchyPathVariant.RAW_FALLBACK), details.map { it.variant })
        assertEquals("食品", details.joinToString("") { it.text })
        assertArrayEquals("食品".toByteArray(Charsets.UTF_8), details.single().text.toByteArray(Charsets.UTF_8))
        val ordinary = hierarchyPathDisplayProjection(path) { "Food" }
        assertTrue(ordinaryHierarchyProjection(ordinary))
        assertEquals(listOf(HierarchyPathVariant.DISPLAY to "Food", HierarchyPathVariant.RAW to "食品"),
            ordinary.single().variants)
    }

    @Test fun staleAAfterBackAndBDoesNotChooseOrNavigateAndOldListCannotApply() {
        val phase = phase()
        val nav = HierarchyPathNavigation(phase) { it === phase }
        val a = row(phase, 2L)
        val b = row(phase, 4L)
        val originalList = categories(nav)
        val applied = mutableListOf<HierarchyPickerRowEntry>()
        assertTrue(nav.viewRow(originalList, a))
        val oldA = details(nav)
        assertFalse(nav.chooseList(originalList, b, { applied += it }))
        assertFalse(nav.viewRow(originalList, b))
        assertTrue(nav.back(oldA))
        val newList = categories(nav)
        assertNotSame(originalList, newList)
        assertFalse(nav.chooseList(originalList, b) { applied += it })
        assertTrue(nav.viewRow(newList, b))
        val currentB = details(nav)
        assertFalse(nav.back(oldA))
        assertFalse(nav.chooseDetails(oldA) { applied += it })
        assertSame(currentB, nav.page.value)
        assertTrue(nav.chooseDetails(currentB) { applied += it })
        assertEquals(1, applied.size)
        assertSame(b, applied.single())
        assertFalse(nav.chooseDetails(currentB) { applied += it })
    }

    @Test fun sameCanonicalRowReopenedAfterBackGetsNewDetailsIdentity() {
        val phase = phase()
        val nav = HierarchyPathNavigation(phase) { it === phase }
        val a = row(phase, 2L)
        assertTrue(nav.viewRow(categories(nav), a))
        val first = details(nav)
        assertTrue(nav.back(first))
        assertTrue(nav.viewRow(categories(nav), a))
        val fresh = details(nav)
        assertNotSame(first, fresh)
        assertSame((first.content as HierarchyPathDetails.GraphRow).entry,
            (fresh.content as HierarchyPathDetails.GraphRow).entry)
        var calls = 0
        assertFalse(nav.back(first))
        assertFalse(nav.chooseDetails(first) { calls++ })
        assertTrue(nav.chooseDetails(fresh) { calls++ })
        assertEquals(1, calls)
        assertFalse(nav.chooseDetails(fresh) { calls++ })
    }

    @Test fun historicalDetailsAreDisplayOnlyAndStaleListClearCannotActAfterReturn() {
        val phase = phase(selected = true)
        val nav = HierarchyPathNavigation(phase) { it === phase }
        val list = categories(nav)
        val a = row(phase, 2L)
        var applies = 0
        var clears = 0
        assertTrue(nav.viewHistorical(list))
        val historical = details(nav)
        assertSame(phase.request.entry.displayed.hierarchySelection,
            (historical.content as HierarchyPathDetails.Historical).selection)
        assertFalse(nav.chooseDetails(historical) { applies++ })
        assertFalse(nav.chooseList(list, a) { applies++ })
        assertFalse(nav.clear(list) { clears++ })
        assertTrue(nav.back(historical))
        val returned = categories(nav)
        assertFalse(nav.clear(list) { clears++ })
        assertTrue(nav.viewRow(returned, a))
        val current = details(nav)
        assertFalse(nav.back(historical))
        assertFalse(nav.chooseDetails(historical) { applies++ })
        assertSame(current, nav.page.value)
        assertTrue(nav.back(current))
        val freshList = categories(nav)
        assertTrue(nav.clear(freshList) { assertSame(phase, it); clears++ })
        assertEquals(0, applies)
        assertEquals(1, clears)
        assertFalse(nav.clear(freshList) { clears++ })
    }

    @Test fun stalePhaseAndDisposedNavigationCannotActEvenWithSameRequest() {
        val phase = phase(selected = true)
        var actual: HierarchyPickerState.Owned = phase
        val nav = HierarchyPathNavigation(phase) { it === actual }
        assertTrue(nav.viewHistorical(categories(nav)))
        val old = details(nav)
        actual = HierarchyPickerState.Terminal(phase.request, graph())
        assertFalse(nav.back(old))
        assertFalse(nav.chooseDetails(old) { error("old apply") })
        val currentNav = HierarchyPathNavigation(actual) { it === actual }
        val currentList = categories(currentNav)
        nav.dispose()
        assertFalse(nav.back(old))
        assertTrue(currentNav.viewHistorical(currentList))
        val currentDetails = details(currentNav)
        assertFalse(nav.back(old))
        assertSame(currentDetails, currentNav.page.value)
        currentNav.dispose()
        assertFalse(currentNav.back(details(currentNav)))
    }

    @Test fun loadingHistoricalAndTypedFailureRetryRemainExactListActions() {
        val terminal = phase(selected = true, observation = CategoryHierarchyObservation.TooMany)
        val loading = HierarchyPickerState.Loading(terminal.request)
        var actual: HierarchyPickerState.Owned = loading
        val loadingNav = HierarchyPathNavigation(loading) { it === actual }
        assertTrue(loadingNav.viewHistorical(categories(loadingNav)))
        val old = details(loadingNav)
        assertFalse(loadingNav.chooseDetails(old) { error("historical apply") })
        actual = terminal
        assertFalse(loadingNav.back(old))
        val nav = HierarchyPathNavigation(terminal) { it === actual }
        val first = categories(nav)
        assertTrue(nav.viewHistorical(first))
        assertFalse(nav.retry(first) { error("hidden retry") })
        assertTrue(nav.back(details(nav)))
        assertFalse(nav.retry(first) { error("stale retry") })
        var calls = 0
        val current = categories(nav)
        assertTrue(nav.retry(current) { assertSame(terminal, it); calls++ })
        assertEquals(1, calls)
        assertFalse(nav.retry(current) { calls++ })
    }

    @Test fun predicateReentryInvalidatesOldListBeforeItCanOpenOrChoose() {
        val phase = phase()
        val a = row(phase, 2L)
        lateinit var nav: HierarchyPathNavigation
        var reenter = false
        nav = HierarchyPathNavigation(phase) {
            if (reenter) {
                reenter = false
                assertTrue(nav.viewRow(categories(nav), a))
                assertTrue(nav.back(details(nav)))
            }
            true
        }
        val old = categories(nav)
        reenter = true
        assertFalse(nav.chooseList(old, a) { error("stale apply") })
        assertNotSame(old, categories(nav))
        assertFalse(nav.viewRow(old, a))
    }

    @Test fun synchronousPageObserverCannotOverwriteNewDetailsOrDuplicateProcessingAction() = runBlocking {
        val phase = phase()
        val nav = HierarchyPathNavigation(phase) { it === phase }
        val a = row(phase, 2L)
        val b = row(phase, 4L)
        var replaced = false
        var consumed = false
        var calls = 0
        val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.page.collect { p ->
                if (p is HierarchyPathPage.Details && !replaced) {
                    replaced = true
                    assertTrue(nav.back(p))
                    assertTrue(nav.viewRow(categories(nav), b))
                } else if (p is HierarchyPathPage.Processing && !consumed) {
                    consumed = true
                    val old = p.previous as HierarchyPathPage.Details
                    assertFalse(nav.chooseDetails(old) { calls++ })
                    assertFalse(nav.back(old))
                }
            }
        }
        try {
            assertFalse(nav.viewRow(categories(nav), a))
            assertTrue(replaced)
            val freshB = details(nav)
            assertSame(b, (freshB.content as HierarchyPathDetails.GraphRow).entry)
            assertTrue(nav.chooseDetails(freshB) { calls++ })
            assertTrue(consumed)
            assertEquals(1, calls)
            val retry = details(nav)
            assertNotSame(freshB, retry)
            assertFalse(nav.chooseDetails(freshB) { calls++ })
            assertSame(b, (retry.content as HierarchyPathDetails.GraphRow).entry)
        } finally { watcher.cancelAndJoin() }
    }

    @Test fun processingDisposalOrPhaseDriftRefusesExternalCallback() = runBlocking {
        val phase = phase()
        val a = row(phase, 2L)
        for (dispose in listOf(false, true)) {
            var current = true
            val nav = HierarchyPathNavigation(phase) { current }
            var observed = false
            val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                nav.page.collect { p ->
                    if (p is HierarchyPathPage.Processing) {
                        observed = true
                        if (dispose) nav.dispose() else current = false
                    }
                }
            }
            try {
                assertFalse(nav.chooseList(categories(nav), a) { error("invalid external callback") })
                assertTrue(observed)
                assertTrue(nav.page.value is HierarchyPathPage.Processing)
            } finally { watcher.cancelAndJoin() }
        }
    }
}
