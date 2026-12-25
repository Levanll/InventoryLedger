package cn.levanll.inventory.ui

/** Main-confined exact old detail and newly published parent ownership.
 * A potentially reentrant visibility predicate is bracketed by identity checks.
 */
internal fun ownsRemovedSettingsTransition(
    admission: Any,
    parent: Any,
    oldDetail: StatsDetailPhase,
    currentAdmission: () -> Any,
    currentParent: () -> Any?,
    currentDetail: () -> StatsDetailPhase,
    visible: () -> Boolean
): Boolean {
    fun matches(): Boolean = currentAdmission() === admission &&
        currentParent() === parent && currentDetail() === oldDetail
    return matches() && visible() && matches()
}
