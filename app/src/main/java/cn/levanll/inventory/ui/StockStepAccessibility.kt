package cn.levanll.inventory.ui

import cn.levanll.inventory.i18n.Lang

/** Use only the item name and spec already shown on the stock card. */
internal fun stockStepAccessibilityLabel(name: String, spec: String, adding: Boolean, lang: Lang): String {
    val itemName = name.trim().ifEmpty { if (lang == Lang.ZH) "商品" else "item" }
    val itemSpec = spec.trim()
    return when (lang) {
        Lang.ZH -> {
            val subject = if (itemSpec.isEmpty()) itemName else "$itemName（$itemSpec）"
            val action = if (adding) "增加库存" else "减少库存"
            "$action：$subject"
        }
        Lang.EN -> {
            val subject = if (itemSpec.isEmpty()) itemName else "$itemName ($itemSpec)"
            val action = if (adding) "Add stock" else "Remove stock"
            "$action: $subject"
        }
    }
}
