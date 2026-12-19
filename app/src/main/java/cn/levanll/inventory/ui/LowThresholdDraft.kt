package cn.levanll.inventory.ui

import java.math.BigDecimal

private val commaDecimal = Regex("[+]?[0-9]*,[0-9]*")

internal fun parseLowThresholdDraft(raw: String): Double? {
    val text = raw.trim()
    if (text.isEmpty()) return 0.0
    val value = text.toDoubleOrNull() ?: if (commaDecimal.matches(text)) {
        text.replace(',', '.').toDoubleOrNull()
    } else null
    // The service rounds by multiplying by 100 before Math.round. Reject saturation.
    return value?.takeIf { it.isFinite() && it >= 0.0 && it * 100.0 < Long.MAX_VALUE.toDouble() }
}

internal fun formatLowThresholdDefault(value: Double): String {
    if (value <= 0.0 || parseLowThresholdDraft(value.toString()) == null) return ""
    return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
}
