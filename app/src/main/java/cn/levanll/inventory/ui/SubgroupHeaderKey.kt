package cn.levanll.inventory.ui

// Length makes the root/subgroup boundary unambiguous even when names contain delimiters.
internal fun subgroupHeaderKey(rootName: String, subName: String): String =
    "h2_${rootName.length}:$rootName$subName"
