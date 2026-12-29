package cn.levanll.inventory.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.levanll.inventory.i18n.Lang

/** Only actual InventoryScreen supplies this typed snapshot; no caller Boolean grants a launch. */
internal class RestockShareLive(
    val terminal: RestockDialogState,
    val inventory: InventoryUiState,
    val inventoryShowing: Boolean,
    val inboundShowing: Boolean,
    val resumed: Boolean,
    val priority: InventoryModalPriority,
    val pickerClosed: Boolean,
    val journalClosed: Boolean,
    val language: Lang,
    val languageEpoch: Any
) {
    fun allows(expected: RestockDialogState.Terminal): Boolean =
        terminal === expected && inventoryShowing && !inboundShowing && resumed &&
            inventory.allowsRestockAfterExpiry && priority == InventoryModalPriority.NONE &&
            pickerClosed && journalClosed
}

internal sealed interface RestockSharePane {
    data object ListView : RestockSharePane
    class Blocked(val reason: RestockShareUnavailable) : RestockSharePane
    class Preview internal constructor(
        val model: RestockSharePreview,
        internal val foreground: Any,
        internal val inventory: InventoryUiState,
        internal val languageEpoch: Any
    ) : RestockSharePane
    data object LaunchFailed : RestockSharePane
}

/** One exact current terminal/parent; selection uses an independent epoch, not row equivalence. */
internal class RestockShareDialogRoute(
    internal val parent: Any,
    internal val terminal: RestockDialogState.Terminal,
    private val live: () -> RestockShareLive
) {
    var filter by mutableStateOf(RestockFilter.ALL)
        private set
    var pane by mutableStateOf<RestockSharePane>(RestockSharePane.ListView)
        private set
    private var epoch: Any by mutableStateOf(Any())
    private var reserved: Attempt? = null
    private var consumed: Attempt? = null
    private var disposed=false

    internal class Attempt internal constructor(
        internal val preview: RestockSharePane.Preview,
        internal val text: String,
        internal val language: Lang,
        internal val reservationEpoch: Any
    )

    /** Any future launch must require a fresh preview after this point. */
    private fun reset(next: Any) {
        reserved = null
        consumed = null
        epoch = next
        if (epoch === next && reserved == null && consumed == null) pane = RestockSharePane.ListView
    }

    fun retire() = reset(Any())

    fun dispose() { disposed=true; retire() }

    fun selectionTicket(): Any = epoch

    fun cancelPreview(expected: RestockSharePane.Preview) {
        if (pane === expected) retire()
    }

    fun select(expected: RestockDialogState.Terminal, ticket: Any, selected: RestockFilter) {
        if (disposed || terminal !== expected || live().terminal !== expected || ticket !== epoch || pane is RestockSharePane.Preview) return
        // Even same selection callbacks cannot revive a detached preview.
        val next=Any()
        reset(next)
        if (epoch === next && !disposed) filter = selected
    }

    internal fun isAttachable(): Boolean = !disposed && live().terminal === terminal && !disposed
    internal fun isCurrent(): Boolean = !disposed && live().allows(terminal) && !disposed

    internal fun prepare(foreground: Any, ticket: Any) {
        if (disposed || ticket !== epoch || pane is RestockSharePane.Preview) return
        val requestEpoch = Any()
        reset(requestEpoch)
        if (epoch !== requestEpoch || disposed) return
        val selected = filter
        val current = live()
        if (!current.allows(terminal) || epoch !== requestEpoch || filter != selected || disposed) return
        val result = prepareRestockSharePreview(terminal, selected, current.language, requestEpoch)
        val after = live()
        if (disposed || epoch !== requestEpoch || filter != selected || !after.allows(terminal) ||
            after.inventory !== current.inventory || after.languageEpoch !== current.languageEpoch ||
            after.language != current.language) return
        pane = when (result) {
            is RestockShareResult.Ready -> RestockSharePane.Preview(result.preview, foreground,
                current.inventory, current.languageEpoch)
            is RestockShareResult.Unavailable -> RestockSharePane.Blocked(result.reason)
        }
    }

    private fun owns(expected: RestockSharePane.Preview, foreground: Any, checkEpoch: Boolean): Boolean {
        val now = live()
        return !disposed && now.allows(terminal) && foreground === expected.foreground &&
            now.inventory === expected.inventory && now.languageEpoch === expected.languageEpoch &&
            now.language == expected.model.language && filter == expected.model.filter &&
            (!checkEpoch || expected.model.matches(now.terminal, filter, now.language, epoch))
    }

    internal fun reserve(expected: RestockSharePane.Preview, foreground: Any): Attempt? {
        val before=epoch
        if (pane !== expected || !owns(expected, foreground, true) ||
            disposed || pane !== expected || epoch !== before) return null
        val next=Any()
        val attempt = Attempt(expected, expected.model.text, expected.model.language,next)
        // Detach before any outer framework boundary or reentrant callback.
        reserved = attempt
        consumed = null
        epoch = next
        if (reserved !== attempt || epoch !== next || disposed) return null
        pane = RestockSharePane.ListView
        return attempt.takeIf { reserved === it && epoch === next && !disposed }
    }

    internal fun consume(expected: Attempt, foreground: Any): Boolean {
        if (reserved !== expected || epoch !== expected.reservationEpoch) return false
        val allowed=owns(expected.preview, foreground, false)
        // owns() observes callback-capable live state. Never reinstall a
        // revoked reservation or overwrite a newer preview after that call.
        if (!allowed || disposed || reserved !== expected ||
            epoch !== expected.reservationEpoch || pane !== RestockSharePane.ListView) {
            if (reserved === expected) retire()
            return false
        }
        reserved = null
        consumed = expected
        return isConsumed(expected)
    }

    internal fun isConsumed(expected: Attempt): Boolean =
        !disposed && reserved == null && consumed === expected &&
            epoch === expected.reservationEpoch && pane === RestockSharePane.ListView

    internal fun cancelAttempt(expected: Attempt) {
        if (reserved === expected || consumed === expected) retire()
    }

    internal fun finish(foreground: Any, expected: Attempt, failed: Boolean) {
        if (!isConsumed(expected)) return
        val allowed = failed && owns(expected.preview, foreground, false)
        if (!isConsumed(expected)) return
        consumed = null
        if (allowed && epoch === expected.reservationEpoch && pane === RestockSharePane.ListView &&
            reserved == null && consumed == null && !disposed) pane = RestockSharePane.LaunchFailed
    }

    fun visiblePane(): RestockSharePane {
        val shown = pane as? RestockSharePane.Preview ?: return pane
        return if (owns(shown, shown.foreground, true) && pane === shown) shown else RestockSharePane.ListView
    }

    internal fun preemptIfIneligible() {
        val shown = pane as? RestockSharePane.Preview ?: return
        if (!owns(shown, shown.foreground, true) && pane === shown) retire()
    }
}

/** MainActivity-owned exact parent, foreground, route registry. JVM-testable; native launch stays outside. */
internal class RestockShareGate {
    private var parent: Any? = null
    private var foreground: Any? = null
    private var route: RestockShareDialogRoute? = null
    private var revision: Any = Any()

    fun attachParent(expected: Any) {
        if (parent === expected) return
        revision=Any()
        val old=route
        route = null
        parent = expected
        old?.dispose()
    }

    fun replaceParent(old: Any, next: Any) {
        if (parent === old) attachParent(next)
    }

    fun detachParent(expected: Any) {
        if (parent !== expected) return
        revision=Any()
        val old=route
        route = null
        parent = null
        old?.dispose()
    }

    fun resume(expected: Any) {
        val changed=foreground !== expected
        if (changed) revision=Any()
        foreground = expected
        if (changed) route?.retire()
    }

    fun pause() {
        revision=Any()
        foreground = null
        route?.retire()
    }

    fun destroy() {
        revision=Any()
        foreground=null
        val old=route
        route=null
        parent=null
        old?.dispose()
    }

    fun attachRoute(expected: RestockShareDialogRoute) {
        val before=revision
        if (parent !== expected.parent || route === expected || !expected.isAttachable() ||
            revision !== before || parent !== expected.parent || route === expected) return
        revision=Any()
        val old=route
        route = expected
        old?.dispose()
    }

    fun detachRoute(expected: RestockShareDialogRoute) {
        if (route === expected) { revision=Any(); route = null }
        expected.dispose()
    }

    private fun contextMatches(expected: RestockShareDialogRoute, liveForeground: Any, before: Any): Boolean =
        revision === before && parent === expected.parent && route === expected && foreground === liveForeground

    private fun owns(expected: RestockShareDialogRoute, liveForeground: Any, before: Any): Boolean =
        contextMatches(expected,liveForeground,before) && expected.isCurrent() &&
            contextMatches(expected,liveForeground,before)

    fun prepare(expected: RestockShareDialogRoute, liveForeground: Any, ticket: Any) {
        val before=revision
        if (owns(expected,liveForeground,before)) expected.prepare(liveForeground,ticket)
    }

    fun reserve(expected: RestockShareDialogRoute, preview: RestockSharePane.Preview,
                liveForeground: Any): RestockShareDialogRoute.Attempt? {
        val before=revision
        if (!owns(expected,liveForeground,before)) return null
        val attempt=expected.reserve(preview,liveForeground)?:return null
        if (!contextMatches(expected,liveForeground,before)) {
            expected.cancelAttempt(attempt)
            return null
        }
        return attempt
    }

    fun consume(expected: RestockShareDialogRoute, attempt: RestockShareDialogRoute.Attempt,
                liveForeground: Any): Boolean {
        val before=revision
        if (!owns(expected,liveForeground,before) || !expected.consume(attempt,liveForeground) ||
            !contextMatches(expected,liveForeground,before) || !expected.isConsumed(attempt)) {
            expected.cancelAttempt(attempt)
            return false
        }
        return true
    }

    /** Non-callback final witness immediately before the Activity crosses the Android boundary. */
    fun confirmsConsumed(expected: RestockShareDialogRoute, attempt: RestockShareDialogRoute.Attempt,
                         liveForeground: Any): Boolean =
        contextMatches(expected,liveForeground,revision) && expected.isConsumed(attempt)

    fun finish(expected: RestockShareDialogRoute, attempt: RestockShareDialogRoute.Attempt,
               liveForeground: Any, failed: Boolean) {
        val before=revision
        if (owns(expected,liveForeground,before)) expected.finish(liveForeground,attempt,failed)
        else expected.cancelAttempt(attempt)
    }
}
