package cn.levanll.inventory.ui

import cn.levanll.inventory.i18n.Lang

/** Use only the item name and spec already shown on the stock card. */
internal fun stockStepAccessibilityLabel(
    name: String,
    spec: String,
    adding: Boolean,
    lang: Lang,
    removalAmount: String? = null
): String {
    val itemName = name.trim().ifEmpty { if (lang == Lang.ZH) "商品" else "item" }
    val itemSpec = spec.trim()
    return when (lang) {
        Lang.ZH -> {
            val subject = if (itemSpec.isEmpty()) itemName else "$itemName（$itemSpec）"
            val action = if (adding) "增加库存" else if (removalAmount == null) "减少库存" else "出库 $removalAmount"
            "$action：$subject"
        }
        Lang.EN -> {
            val subject = if (itemSpec.isEmpty()) itemName else "$itemName ($itemSpec)"
            val action = if (adding) "Add stock" else if (removalAmount == null) "Remove stock" else "Remove $removalAmount"
            "$action: $subject"
        }
    }
}
