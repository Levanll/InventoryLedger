package cn.levanll.inventory.domain.recovery

/**
 * Typed logical rows for the offline recovery contract. These are not Room entities.
 * No database, preferences, file picker, restore or runtime app integration.
 */
internal data class RecoveryCategoryRow(
    val id: Long,
    val name: String,
    val parentId: Long?,
    val depth: Int,
    val source: String,
    val icon: String?,
    val sort: Int,
    val createdAt: Long
) {
    fun wire(): RecoveryWire = RecoveryWire.obj(
        "id" to RecoveryWire.id(id),
        "name" to RecoveryWire.text(name),
        "parent_id" to (parentId?.let { RecoveryWire.id(it) } ?: RecoveryWire.nil()),
        "depth" to RecoveryWire.int(depth),
        "source" to RecoveryWire.text(source),
        "icon" to (icon?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "sort" to RecoveryWire.int(sort),
        "created_at" to RecoveryWire.longString(createdAt)
    )
}

internal data class RecoveryItemRow(
    val id: Long,
    val name: String,
    val spec: String,
    val unit: String,
    val barcode: String?,
    val categoryId: Long?,
    val quantity: Double,
    val lowThreshold: Double,
    val imageUri: String?,
    val note: String?,
    val expiryEnabled: Boolean,
    val productionDate: Long?,
    val shelfLifeDays: Int?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?
) {
    fun wire(): RecoveryWire = RecoveryWire.obj(
        "id" to RecoveryWire.id(id),
        "name" to RecoveryWire.text(name),
        "spec" to RecoveryWire.text(spec),
        "unit" to RecoveryWire.text(unit),
        "barcode" to (barcode?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "category_id" to (categoryId?.let { RecoveryWire.id(it) } ?: RecoveryWire.nil()),
        "quantity" to RecoveryWire.real(quantity),
        "low_threshold" to RecoveryWire.real(lowThreshold),
        "image_uri" to (imageUri?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "note" to (note?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "expiry_enabled" to RecoveryWire.bool(expiryEnabled),
        "production_date" to (productionDate?.let { RecoveryWire.longString(it) } ?: RecoveryWire.nil()),
        "shelf_life_days" to (shelfLifeDays?.let { RecoveryWire.int(it) } ?: RecoveryWire.nil()),
        "created_at" to RecoveryWire.longString(createdAt),
        "updated_at" to RecoveryWire.longString(updatedAt),
        "deleted_at" to (deletedAt?.let { RecoveryWire.longString(it) } ?: RecoveryWire.nil())
    )
}

internal data class RecoveryStockRecordRow(
    val id: Long,
    val itemId: Long,
    val type: String,
    val delta: Double,
    val beforeQty: Double,
    val afterQty: Double,
    val batchId: String?,
    val reason: String?,
    val note: String?,
    val revertedBy: Long?,
    val createdAt: Long
) {
    fun wire(): RecoveryWire = RecoveryWire.obj(
        "id" to RecoveryWire.id(id),
        "item_id" to RecoveryWire.id(itemId),
        "type" to RecoveryWire.text(type),
        "delta" to RecoveryWire.real(delta),
        "before_qty" to RecoveryWire.real(beforeQty),
        "after_qty" to RecoveryWire.real(afterQty),
        "batch_id" to (batchId?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "reason" to (reason?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "note" to (note?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "reverted_by" to (revertedBy?.let { RecoveryWire.id(it) } ?: RecoveryWire.nil()),
        "created_at" to RecoveryWire.longString(createdAt)
    )
}

internal data class RecoveryCategoryRuleRow(
    val id: Long,
    val token: String,
    val categoryId: Long,
    val weight: Double,
    val source: String,
    val hitCount: Int,
    val updatedAt: Long
) {
    fun wire(): RecoveryWire = RecoveryWire.obj(
        "id" to RecoveryWire.id(id),
        "token" to RecoveryWire.text(token),
        "category_id" to RecoveryWire.id(categoryId),
        "weight" to RecoveryWire.real(weight),
        "source" to RecoveryWire.text(source),
        "hit_count" to RecoveryWire.int(hitCount),
        "updated_at" to RecoveryWire.longString(updatedAt)
    )
}

internal data class RecoveryFormMemoRow(
    val key: String,
    val value: String,
    val updatedAt: Long
) {
    fun wire(): RecoveryWire = RecoveryWire.obj(
        "key" to RecoveryWire.text(key),
        "value" to RecoveryWire.text(value),
        "updated_at" to RecoveryWire.longString(updatedAt)
    )
}

internal data class RecoveryBarcodeMemoRow(
    val id: Long,
    val barcode: String,
    val name: String,
    val brand: String?,
    val spec: String?,
    val categoryId: Long?,
    val hitCount: Int,
    val source: String,
    val updatedAt: Long
) {
    fun wire(): RecoveryWire = RecoveryWire.obj(
        "id" to RecoveryWire.id(id),
        "barcode" to RecoveryWire.text(barcode),
        "name" to RecoveryWire.text(name),
        "brand" to (brand?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "spec" to (spec?.let { RecoveryWire.text(it) } ?: RecoveryWire.nil()),
        "category_id" to (categoryId?.let { RecoveryWire.id(it) } ?: RecoveryWire.nil()),
        "hit_count" to RecoveryWire.int(hitCount),
        "source" to RecoveryWire.text(source),
        "updated_at" to RecoveryWire.longString(updatedAt)
    )
}

internal data class RecoverySequences(
    val category: Long,
    val item: Long,
    val stockRecord: Long,
    val categoryRule: Long,
    val barcodeMemo: Long
) {
    fun wire(): RecoveryWire = RecoveryWire.obj(
        "category" to RecoveryWire.longString(category),
        "item" to RecoveryWire.longString(item),
        "stock_record" to RecoveryWire.longString(stockRecord),
        "category_rule" to RecoveryWire.longString(categoryRule),
        "barcode_memo" to RecoveryWire.longString(barcodeMemo)
    )
}

internal data class RecoverySnapshotV1(
    val createdAt: Long,
    val appVersion: String,
    val sequences: RecoverySequences,
    val categories: List<RecoveryCategoryRow>,
    val items: List<RecoveryItemRow>,
    val records: List<RecoveryStockRecordRow>,
    val rules: List<RecoveryCategoryRuleRow>,
    val memos: List<RecoveryFormMemoRow>,
    val barcodes: List<RecoveryBarcodeMemoRow>
) {
    // Python v1 uses str.strip(), whose whitespace set includes NEL and
    // U+001C..U+001F. No supplementary code point is Python whitespace.
    private fun pythonBlank(value: String): Boolean = value.all { ch ->
        when (ch.code) {
            in 0x0009..0x000D, in 0x001C..0x001F,
            0x0020, 0x0085, 0x00A0, 0x1680, in 0x2000..0x200A,
            0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
            else -> false
        }
    }

    fun payload(): RecoveryWire {
        // Bound input before list copies; recheck after copying.
        fun rowCount(vararg sizes: Int): Long = sizes.fold(0L) { sum, n -> sum + n }
        require(rowCount(categories.size, items.size, records.size, rules.size, memos.size, barcodes.size)
            <= 100_000) { "rows_limit" }
        // Copy caller lists at this boundary; no concurrent DB snapshot is claimed.
        val c = categories.toList()
        val i = items.toList()
        val r = records.toList()
        val cr = rules.toList()
        val fm = memos.toList()
        val bm = barcodes.toList()
        require(rowCount(c.size, i.size, r.size, cr.size, fm.size, bm.size) <= 100_000) { "rows_limit" }
        require(!pythonBlank(appVersion)) { "app_version" }

        fun ids(values: List<Long>, high: Long) {
            require(values.all { it > 0 }) { "id" }
            require(values.toSet().size == values.size) { "duplicate_primary" }
            require(high >= (values.maxOrNull() ?: 0L)) { "sequence" }
        }
        ids(c.map { it.id }, sequences.category)
        ids(i.map { it.id }, sequences.item)
        ids(r.map { it.id }, sequences.stockRecord)
        ids(cr.map { it.id }, sequences.categoryRule)
        ids(bm.map { it.id }, sequences.barcodeMemo)
        require(fm.map { it.key }.toSet().size == fm.size) { "duplicate_primary" }
        require(cr.map { it.token }.toSet().size == cr.size) { "unique_category_rule" }
        require(bm.map { it.barcode }.toSet().size == bm.size) { "unique_barcode_memo" }

        val byCategory = c.associateBy { it.id }
        val siblings = HashSet<Pair<Long, String>>()
        for (row in c) {
            require(row.depth in 1..3) { "category_depth" }
            val parent = row.parentId
            if (parent != null) {
                require(parent in byCategory) { "missing_category_parent" }
                require(siblings.add(parent to row.name)) { "unique_category" }
            }
            // Actual graph depth bounded even when stored depth is historical/mismatched.
            val seen = HashSet<Long>()
            var cursor: RecoveryCategoryRow? = row
            while (cursor != null) {
                require(seen.add(cursor.id)) { "category_cycle" }
                require(seen.size <= 3) { "category_tree_depth" }
                cursor = cursor.parentId?.let {
                    byCategory[it] ?: throw IllegalArgumentException("missing_category_parent")
                }
            }
        }
        val itemIds = i.map { it.id }.toSet()
        val byRecord = r.associateBy { it.id }
        val links = HashMap<Long, Long>()
        for (row in r) {
            require(row.itemId in itemIds) { "missing_record_item" }
            require(row.type in setOf("IN", "OUT", "ADJUST")) { "record_type" }
            row.revertedBy?.let {
                require(byRecord[it]?.itemId == row.itemId) { "bad_revert_link" }
                links[row.id] = it
            }
        }
        val done = HashSet<Long>()
        for (start in links.keys) {
            val seen = HashSet<Long>()
            var cursor: Long? = start
            while (cursor != null && cursor in links && cursor !in done) {
                require(seen.add(cursor)) { "revert_cycle" }
                cursor = links[cursor]
            }
            done.addAll(seen)
        }
        // Advisory stale category refs are deliberately not remapped or removed.
        // The separate Python restore preflight is NOT implemented as a restore gate here.
        return RecoveryWire.obj(
            "format" to RecoveryWire.text("inventoryledger.logical-recovery"),
            "format_version" to RecoveryWire.int(1),
            "room_schema" to RecoveryWire.int(4),
            "created_at" to RecoveryWire.longString(createdAt),
            "app_version" to RecoveryWire.text(appVersion),
            "counts" to RecoveryWire.obj(
                "category" to RecoveryWire.int(c.size),
                "item" to RecoveryWire.int(i.size),
                "stock_record" to RecoveryWire.int(r.size),
                "category_rule" to RecoveryWire.int(cr.size),
                "form_memo" to RecoveryWire.int(fm.size),
                "barcode_memo" to RecoveryWire.int(bm.size)
            ),
            "sequences" to sequences.wire(),
            "tables" to RecoveryWire.obj(
                "category" to RecoveryWire.array(c.sortedBy { it.id }.map { it.wire() }),
                "item" to RecoveryWire.array(i.sortedBy { it.id }.map { it.wire() }),
                "stock_record" to RecoveryWire.array(r.sortedBy { it.id }.map { it.wire() }),
                "category_rule" to RecoveryWire.array(cr.sortedBy { it.id }.map { it.wire() }),
                "form_memo" to RecoveryWire.array(fm.sortedWith(Comparator { a, b ->
                    RecoveryWire.compareCodePoints(a.key, b.key)
                }).map { it.wire() }),
                "barcode_memo" to RecoveryWire.array(bm.sortedBy { it.id }.map { it.wire() })
            )
        )
    }

    fun encode(): ByteArray = RecoveryWire.envelope(payload())
}
