package cn.levanll.inventory.domain

/** Escape raw search text for the stock DAO's LIKE clauses using ESCAPE '!'. */
internal fun escapeStockSearchLiteral(keyword: String): String = buildString(keyword.length) {
    for (character in keyword) {
        if (character == '!' || character == '%' || character == '_') append('!')
        append(character)
    }
}
