package cn.levanll.inventory.qa

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoveryWire
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.RECOVERY_DOCUMENT_FILENAME
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** One real Next app, test provider only, on the exact fresh synthetic QA emulator. */
class RecoveryExportActivityQaTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private val device get() = UiDevice.getInstance(inst)
    private lateinit var pickerPackage: String
    private lateinit var pickerComponent: String

    private fun marker(name: String) {
        // Instrumentation status, not raw logcat, no synthetic data or URI.
        inst.sendStatus(2, android.os.Bundle().apply { putString("qa_recovery_marker", name) })
    }

    private fun requireFresh() {
        marker("PREFLIGHT_ARGUMENT")
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true")
        marker("PREFLIGHT_TARGET_ID")
        check(exactQaDevice(context, "cn.levanll.inventory.next"))
        marker("PREFLIGHT_TEST_ID")
        check(exactQaDevice(inst.context, "cn.levanll.inventory.next.test"))
        marker("PREFLIGHT_DB_ABSENT")
        val db = context.getDatabasePath("inventory.db")
        check(listOf("", "-wal", "-shm", "-journal").none { File(db.path + it).exists() })
        marker("PREFLIGHT_PREFS_ABSENT")
        check(prefs().isEmpty())
        // The owned host resolved the exact CreateDocument intent and checked
        // its actual system-package membership. App-local resolveActivity
        // can be visibility-filtered on target SDK 30+, unlike actual launch.
        marker("PREFLIGHT_PICKER_PIN")
        pickerPackage = checkNotNull(InstrumentationRegistry.getArguments().getString("expectedPickerPackage"))
        pickerComponent = checkNotNull(InstrumentationRegistry.getArguments().getString("expectedPickerComponent"))
        check(pickerComponent.substringBefore('/') == pickerPackage && pickerComponent in setOf(
            "com.android.documentsui/com.android.documentsui.picker.PickActivity",
            "com.google.android.documentsui/com.android.documentsui.picker.PickActivity",
            "com.google.android.documentsui/com.google.android.documentsui.picker.PickActivity"))
        marker("FRESH_OWNED")
    }

    private fun prefs(): Map<String, String> {
        val data = File(context.applicationInfo.dataDir).canonicalFile
        val folder = File(data, "shared_prefs")
        if (!folder.exists()) return emptyMap()
        check(folder.canonicalFile.parentFile == data && folder.isDirectory)
        return checkNotNull(folder.listFiles()).associate { f ->
            check(f.name in setOf("i18n.xml", "update_check.xml") &&
                f.canonicalFile.parentFile == folder.canonicalFile && f.isFile && f.length() <= 65536)
            f.name to RecoveryWire.sha256(f.readBytes())
        }
    }

    private data class Cell(val type: Int, val value: Any?)
    private fun snapshot(db: AppDatabase): Map<String, List<List<Cell>>> = runBlocking {
        db.withTransaction {
            val sql = db.openHelper.readableDatabase
            check(sql.inTransaction())
            fun rows(query: String): List<List<Cell>> = sql.query(query).use { c ->
                buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).map { i ->
                        val type = c.getType(i)
                        Cell(type, when (type) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).toRawBits()
                            Cursor.FIELD_TYPE_STRING -> c.getString(i)
                            else -> error("qa_unexpected_storage_type")
                        })
                    })
                }
            }
            check(rows("PRAGMA user_version") == listOf(listOf(Cell(Cursor.FIELD_TYPE_INTEGER,4L))))
            check(rows("PRAGMA integrity_check") == listOf(listOf(Cell(Cursor.FIELD_TYPE_STRING,"ok"))))
            check(rows("PRAGMA foreign_key_check").isEmpty())
            val tables = listOf("category", "item", "stock_record", "category_rule", "form_memo", "barcode_memo")
            val result = linkedMapOf<String, List<List<Cell>>>()
            for (table in tables) {
                val order = if (table == "form_memo") "[key] COLLATE BINARY" else "id"
                result[table] = rows("SELECT * FROM $table ORDER BY $order")
                check(result.getValue(table).isNotEmpty())
                result["schema_$table"] = rows("PRAGMA table_info($table)")
                result["fk_$table"] = rows("PRAGMA foreign_key_list($table)")
                result["idx_$table"] = rows("PRAGMA index_list($table)")
            }
            result["schema"] = rows("SELECT type,name,tbl_name,sql FROM sqlite_schema ORDER BY type,name,tbl_name")
            result["sequence"] = rows("SELECT name,seq FROM sqlite_sequence ORDER BY name COLLATE BINARY")
            result["room"] = rows("SELECT id,identity_hash FROM room_master_table ORDER BY id")
            result["locale"] = rows("SELECT locale FROM android_metadata ORDER BY locale")
            result
        }
    }

    private fun seed(db: AppDatabase) = runBlocking {
        db.withTransaction { RecoveryQaFixture.seed(db.openHelper.writableDatabase) }
        val expected = RecoveryQaFixture.model()
        val exact = RecoveryCapture(db).capture(expected.appVersion, expected.createdAt)
        check(exact.contentEquals(expected.encode())) { "qa_seed_mismatch" }
    }

    private fun tabRole() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun buttonRole() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun openRecovery() {
        val stats = hasText("统计") and tabRole()
        compose.onAllNodes(stats).assertCountEquals(1)
        compose.onNode(stats).performClick().assertIsSelected()
        val settings = hasContentDescription("设置") and buttonRole()
        compose.waitUntil(15_000) { compose.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
        compose.onNode(settings).performClick()
        compose.onNodeWithTag("settings.recovery.review").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("recovery.review.screen").assertIsDisplayed()
    }

    private fun openDisclosureAndPicker(phase: String) {
        check(phase in setOf("GOOD", "CANCEL", "DENIED"))
        compose.onNodeWithTag("recovery.review.list").performScrollToNode(hasTestTag("recovery.review.export"))
        compose.onNodeWithTag("recovery.review.export").assertIsEnabled().performClick()
        compose.onNodeWithTag("recovery.export.screen").assertIsDisplayed()
        compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.privacy"))
        compose.onNodeWithTag("recovery.export.privacy").assertIsDisplayed().assert(hasText("未加密、未脱敏", substring = true))
        compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.restore"))
        compose.onNodeWithTag("recovery.export.restore").assertIsDisplayed().assert(hasText("目前不支持导入或恢复", substring = true))
        compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.choose"))
        marker(phase + "_DISCLOSURE")
        compose.onNodeWithTag("recovery.export.choose").assertIsEnabled().performClick()
        waitFor { device.currentPackageName == pickerPackage }
        checkFilename()
        marker(phase + "_PICKER_VISIBLE")
    }

    private fun waitFor(predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < end) {
            if (predicate()) return
            SystemClock.sleep(200)
        }
        error("qa_system_picker_timeout")
    }

    private fun requirePickerActivity() {
        check(device.currentPackageName == pickerPackage)
        // Exact owned API34 emulator only. Observe resumed component; no
        // command output or other application information is retained/emitted.
        val dump = ParcelFileDescriptor.AutoCloseInputStream(
            inst.uiAutomation.executeShellCommand("dumpsys activity activities")
        ).use { input ->
            val sink = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            while (true) {
                val n = input.read(chunk)
                if (n == -1) break
                check(n in 1..chunk.size && sink.size() + n <= 256 * 1024)
                sink.write(chunk, 0, n)
            }
            sink.toString("UTF-8")
        }
        val resumed = dump.lineSequence().filter {
            Regex("(?:mResumedActivity|topResumedActivity)\\s*[:=]").containsMatchIn(it)
        }.toList()
        val activity = pickerComponent.substringAfter('/')
        val forms = if (activity.startsWith(pickerPackage + "."))
            listOf(pickerComponent, pickerPackage + "/" + activity.removePrefix(pickerPackage))
            else listOf(pickerComponent)
        val exact = Regex("(?<!\\S)(?:" + forms.joinToString("|") { Regex.escape(it) } + ")(?=\\s|\\}|$)")
        check(resumed.isNotEmpty() && resumed.all { exact.containsMatchIn(it) }) { "qa_picker_component" }
    }

    private fun select(query: BySelector): List<UiObject2> {
        requirePickerActivity()
        return device.findObjects(query)
    }

    private fun scopedClickable(node: UiObject2): UiObject2 {
        val labelBounds = node.visibleBounds
        var parent: UiObject2? = node
        for (i in 0..3) {
            val current = parent ?: break
            check(current.applicationPackage == pickerPackage)
            if (current.isClickable) {
                check(current.isEnabled && current.visibleBounds.contains(labelBounds) &&
                    current.visibleBounds.height() < device.displayHeight / 2)
                return current
            }
            parent = current.parent
        }
        error("qa_no_owned_clickable")
    }

    private enum class DrawerProfile { CLOSED, OPEN, UNKNOWN }

    /**
     * Actual V5 DocumentsUI 340818080 exposed the same sole Show roots
     * toolbar control in both profiles; the four unique visible structural
     * containers distinguished them. Do not infer state from Hide roots.
     */
    private fun drawerProfile(): DrawerProfile {
        requirePickerActivity()
        val show = select(By.pkg(pickerPackage).desc("Show roots")).size
        val hide = select(By.pkg(pickerPackage).desc("Hide roots")).size
        val roots = resourceNodes("roots_list").count { visible(it) }
        val container = resourceNodes("container_roots").count { visible(it) }
        val drawer = resourceNodes("drawer_roots").count { visible(it) }
        val toolbar = resourceNodes("toolbar").count { visible(it) }
        val rootsToolbar = resourceNodes("roots_toolbar").count { visible(it) }
        requirePickerActivity()
        if (show != 1 || hide != 0 || toolbar != 1) return DrawerProfile.UNKNOWN
        return when {
            roots == 0 && container == 0 && drawer == 0 && rootsToolbar == 0 -> DrawerProfile.CLOSED
            roots == 1 && container == 1 && drawer == 1 && rootsToolbar == 1 -> DrawerProfile.OPEN
            else -> DrawerProfile.UNKNOWN
        }
    }

    private fun requireDrawerProfile(expected: DrawerProfile) {
        check(expected != DrawerProfile.UNKNOWN && drawerProfile() == expected) { "qa_drawer_profile" }
    }

    private fun click(query: BySelector, profile: DrawerProfile? = null,
        routeGuard: (() -> Unit)? = null) {
        waitFor { device.currentPackageName == pickerPackage && device.findObjects(query).size == 1 }
        fun ownedLabel(): UiObject2 {
            routeGuard?.invoke()
            profile?.let { requireDrawerProfile(it) }
            val label = select(query).single()
            val owner = scopedClickable(label)
            profile?.let { requireDrawerProfile(it) }
            routeGuard?.invoke()
            return owner
        }
        val first = ownedLabel().visibleBounds
        val second = ownedLabel()
        check(first == second.visibleBounds)
        requirePickerActivity()
        profile?.let { requireDrawerProfile(it) }
        routeGuard?.invoke()
        second.click()
    }

    private data class RootLocator(val labelClass: String?, val labelResource: String?,
        val ownerClass: String?, val ownerResource: String?, val labelBounds: android.graphics.Rect,
        val ownerBounds: android.graphics.Rect)
    private data class RootClickWitness(val owner: UiObject2, val locator: RootLocator)

    /** Same sole scoped row action and drawer as the previously accepted
     * path. Report fixed progress only, never actual locator/bounds values. */
    private fun clickRoot(title: String, phase: String) {
        check((title == QA_GOOD_TITLE && phase == "GOOD") ||
            (title == QA_DENIED_TITLE && phase == "DENIED"))
        val query = By.pkg(pickerPackage).text(title)
        fun progress(step: String) {
            check(step in setOf("WAIT", "UNIQUE", "FIRST_DRAWER", "FIRST_LABEL",
                "FIRST_OWNER", "FIRST_LOCATOR", "FIRST_VERIFIED", "SECOND_DRAWER",
                "SECOND_LABEL", "SECOND_OWNER", "SECOND_LOCATOR", "SECOND_VERIFIED",
                "BOUNDS_CHECK", "BOUNDS_MATCH", "LOCATOR_CHECK", "LOCATOR_MATCH",
                "FINAL_OWNER", "FINAL_DRAWER", "TAP_ATTEMPT", "TAP_RETURNED"))
            marker(phase + "_ROOT_CLICK_" + step)
        }
        progress("WAIT")
        waitFor { device.currentPackageName == pickerPackage && device.findObjects(query).size == 1 }
        progress("UNIQUE")
        fun witness(pass: String): RootClickWitness {
            check(pass == "FIRST" || pass == "SECOND")
            requireDrawerProfile(DrawerProfile.OPEN)
            progress(pass+"_DRAWER")
            val label = select(query).single()
            check(hierarchy(label) == "ROOTS_LIST" && visible(label) && label.isEnabled)
            progress(pass+"_LABEL")
            val owner = scopedClickable(label)
            check(hierarchy(owner) == "ROOTS_LIST" && !knownResource("roots_list", owner.resourceName) &&
                visible(owner))
            progress(pass+"_OWNER")
            val locator = RootLocator(label.className, label.resourceName, owner.className,
                owner.resourceName, android.graphics.Rect(label.visibleBounds),
                android.graphics.Rect(owner.visibleBounds))
            progress(pass+"_LOCATOR")
            requireDrawerProfile(DrawerProfile.OPEN)
            progress(pass+"_VERIFIED")
            return RootClickWitness(owner, locator)
        }
        val first = witness("FIRST")
        val second = witness("SECOND")
        progress("BOUNDS_CHECK")
        check(first.locator.ownerBounds == second.locator.ownerBounds &&
            first.locator.labelBounds == second.locator.labelBounds)
        progress("BOUNDS_MATCH")
        progress("LOCATOR_CHECK")
        check(first.locator == second.locator)
        progress("LOCATOR_MATCH")
        requirePickerActivity()
        progress("FINAL_OWNER")
        requireDrawerProfile(DrawerProfile.OPEN)
        progress("FINAL_DRAWER")
        // One action only; no coordinate fallback or repeat after failure.
        progress("TAP_ATTEMPT")
        second.owner.click()
        progress("TAP_RETURNED")
    }

    private fun checkFilename(routeGuard: (() -> Unit)? = null) {
        val filename = By.pkg(pickerPackage).clazz("android.widget.EditText").text(RECOVERY_DOCUMENT_FILENAME)
        waitFor { device.currentPackageName == pickerPackage && device.findObjects(filename).size == 1 }
        routeGuard?.invoke()
        val label = select(filename).single()
        check(label.isEnabled && (routeGuard == null || visible(label)))
        routeGuard?.invoke()
    }

    private fun amount(n: Int): String = when (n) { 0 -> "ZERO"; 1 -> "ONE"; else -> "MANY" }

    private fun knownResource(name: String, resource: String?): Boolean =
        resource == "com.android.documentsui:id/$name" || resource == "com.google.android.documentsui:id/$name"

    private fun resourceNodes(name: String): List<UiObject2> =
        device.findObjects(By.pkg(pickerPackage).res("com.android.documentsui:id/$name")) +
            device.findObjects(By.pkg(pickerPackage).res("com.google.android.documentsui:id/$name"))

    private fun visible(node: UiObject2): Boolean {
        val b = node.visibleBounds
        return b.width() > 0 && b.height() > 0 && b.left >= 0 && b.top >= 0 &&
            b.right <= device.displayWidth && b.bottom <= device.displayHeight
    }

    private fun hierarchy(node: UiObject2): String {
        var current: UiObject2? = node
        repeat(10) {
            val n = current ?: return "OTHER"
            if (n.applicationPackage != pickerPackage) return "FOREIGN"
            val name = n.resourceName
            when {
                knownResource("roots_list", name) -> return "ROOTS_LIST"
                knownResource("container_roots", name) -> return "CONTAINER_ROOTS"
                knownResource("drawer_roots", name) -> return "DRAWER_ROOTS"
                knownResource("roots_toolbar", name) -> return "ROOTS_TOOLBAR"
                knownResource("toolbar", name) -> return "TOOLBAR"
            }
            current = n.parent
        }
        return "OTHER"
    }

    private fun clickableOwner(node: UiObject2): String {
        val label = node.visibleBounds
        var current: UiObject2? = node
        for (i in 0..3) {
            val n = current ?: return "NONE"
            if (n.applicationPackage != pickerPackage) return "FOREIGN"
            if (n.isClickable) {
                if (!n.isEnabled) return "DISABLED"
                if (!visible(n) || !n.visibleBounds.contains(label) ||
                    n.visibleBounds.height() >= device.displayHeight / 2) return "BAD_BOUNDS"
                return if (i == 0) "SELF" else "ANCESTOR"
            }
            current = n.parent
        }
        return "NONE"
    }

    // Only fixed enums, no node text/description, coordinates, raw IDs or screenshot.
    private fun describe(nodes: List<UiObject2>): String {
        val count = amount(nodes.size)
        if (nodes.size != 1) return "$count,NA,NA,NA,NA,NA"
        val n = nodes.single()
        val kind = when (n.className) {
            "android.widget.ImageButton", "androidx.appcompat.widget.AppCompatImageButton" -> "IMAGE_BUTTON"
            "android.widget.Button", "androidx.appcompat.widget.AppCompatButton" -> "BUTTON"
            "android.widget.TextView", "androidx.appcompat.widget.AppCompatTextView" -> "TEXT"
            "android.widget.LinearLayout", "android.widget.FrameLayout" -> "LAYOUT"
            "android.widget.ListView", "androidx.recyclerview.widget.RecyclerView" -> "LIST"
            else -> "OTHER"
        }
        val enabled = if (n.isEnabled) "YES" else "NO"
        val shown = if (visible(n)) "YES" else "NO"
        return listOf(count, kind, enabled, shown, clickableOwner(n), hierarchy(n)).joinToString(",")
    }

    private fun pickerObservation(phase: String, point: String, mustOwn: Boolean) {
        check(phase in setOf("GOOD", "CANCEL", "DENIED"))
        val owner = try { requirePickerActivity(); true } catch (_: Exception) { false }
        fun describeSafe(query: BySelector): String = if (!owner) "NA,NA,NA,NA,NA,NA" else try {
            describe(device.findObjects(query))
        } catch (_: Exception) { "NA,NA,NA,NA,NA,NA" }
        fun countSafe(name: String): String = if (!owner) "NA" else try {
            amount(resourceNodes(name).count { visible(it) })
        } catch (_: Exception) { "NA" }
        fun rootsProfile(): String = if (!owner) "NA,NA,NA,NA,NA" else try {
            val lists = resourceNodes("roots_list").filter { visible(it) }
            val count = amount(lists.size)
            if (lists.size != 1) "$count,NA,NA,NA,NA" else {
                val node = lists.single()
                val kind = if (node.className == "android.widget.ListView") "LIST_VIEW" else "OTHER"
                listOf(count, kind, if (node.isEnabled) "YES" else "NO",
                    if (node.isScrollable) "YES" else "NO", if (rootsListChain(node)) "YES" else "NO").joinToString(",")
            }
        } catch (_: Exception) { "NA,NA,NA,NA,NA" }
        val observed = listOf(
            describeSafe(By.pkg(pickerPackage).desc("Show roots")),
            describeSafe(By.pkg(pickerPackage).desc("Hide roots")),
            describeSafe(By.pkg(pickerPackage).text(QA_GOOD_TITLE)),
            describeSafe(By.pkg(pickerPackage).text(QA_DENIED_TITLE)),
            countSafe("roots_list"), countSafe("container_roots"),
            countSafe("drawer_roots"), countSafe("toolbar"), countSafe("roots_toolbar"), rootsProfile()
        )
        val stillOwned = owner && (try { requirePickerActivity(); true } catch (_: Exception) { false })
        val safe = if (stillOwned) observed else List(4) { "NA,NA,NA,NA,NA,NA" } + List(5) { "NA" } + "NA,NA,NA,NA,NA"
        val fields = listOf(phase, point, if (stillOwned) "EXACT" else "UNCONFIRMED") + safe
        inst.sendStatus(2, android.os.Bundle().apply { putString("qa_picker_observation", fields.joinToString(";")) })
        if (mustOwn) check(stillOwned) { "qa_picker_observation_owner" }
    }

    private inline fun pickerStep(phase: String, failure: String, block: () -> Unit) {
        try { block() } catch (e: Exception) {
            pickerObservation(phase, failure, false)
            throw e
        }
    }

    // One drawer toggle only from the actually observed closed profile.
    // An already-open/unknown starting profile is not an invitation to
    // click the stale Show roots control or invent another close action.
    private fun requireClosedDrawer() {
        waitFor { drawerProfile() == DrawerProfile.CLOSED }
        requireDrawerProfile(DrawerProfile.CLOSED)
    }

    private fun rootsListChain(node: UiObject2): Boolean {
        var current: UiObject2? = node.parent
        var container = false
        var drawer = false
        repeat(10) {
            val n = current ?: return container && drawer
            if (n.applicationPackage != pickerPackage) return false
            if (knownResource("container_roots", n.resourceName)) container = true
            if (knownResource("drawer_roots", n.resourceName) && container) drawer = true
            current = n.parent
        }
        return container && drawer
    }

    private fun exactScrollableRoots(): UiObject2 {
        requireDrawerProfile(DrawerProfile.OPEN)
        val list = resourceNodes("roots_list").filter { visible(it) }.single()
        check(list.applicationPackage == pickerPackage && list.className == "android.widget.ListView" &&
            list.isEnabled && list.isScrollable && rootsListChain(list)) { "qa_roots_list_scope" }
        requireDrawerProfile(DrawerProfile.OPEN)
        return list
    }

    /** AOSP roots-list navigation, not a provider choice. Only downward
     * bounded scrolling in the exact owned list; no alternate tap or root. */
    private fun findSyntheticRoot(title: String, phase: String) {
        check((title == QA_GOOD_TITLE && phase == "GOOD") || (title == QA_DENIED_TITLE && phase == "DENIED"))
        var canAdvance = true
        for (step in 0..4) {
            requireDrawerProfile(DrawerProfile.OPEN)
            pickerObservation(phase, "ROOT_SCAN", true)
            val labels = select(By.pkg(pickerPackage).text(title))
            if (labels.size == 1) {
                val label = labels.single()
                check(hierarchy(label) == "ROOTS_LIST" && visible(label)) { "qa_root_scope" }
                val owner = scopedClickable(label)
                check(hierarchy(owner) == "ROOTS_LIST" && !knownResource("roots_list", owner.resourceName)) { "qa_root_click_scope" }
                requireDrawerProfile(DrawerProfile.OPEN)
                return
            }
            check(labels.isEmpty() && step < 4 && canAdvance) { "qa_synthetic_root_missing" }
            val first = exactScrollableRoots().visibleBounds
            val second = exactScrollableRoots()
            check(first == second.visibleBounds)
            requireDrawerProfile(DrawerProfile.OPEN)
            canAdvance = second.scroll(Direction.DOWN, 0.65f)
            inst.sendStatus(2, android.os.Bundle().apply {
                putString("qa_picker_scroll", phase + ";" + (step + 1) + ";" + (if (canAdvance) "MORE" else "END"))
            })
            SystemClock.sleep(300L)
            requireDrawerProfile(DrawerProfile.OPEN)
        }
        error("qa_root_scan_exhausted")
    }

    // Actual V8 confirmed exactly two copies after sole root selection:
    // toolbar/app_bar and horizontal_breadcrumb/app_bar. The breadcrumb
    // child ID was OTHER; identity is its pinned ancestor, never that ID.
    private val titleRouteResources = listOf("toolbar", "horizontal_breadcrumb", "breadcrumb",
        "header_title", "header_container", "app_bar", "title", "roots_list", "container_roots",
        "drawer_roots", "roots_toolbar", "container_save")

    private fun titleRouteResource(value: String?): String {
        if (value == null) return "NONE"
        if (value == "android:id/title") return "ANDROID_TITLE"
        return titleRouteResources.firstOrNull { knownResource(it, value) } ?: "OTHER"
    }

    private fun titleRouteRole(node: UiObject2): String {
        check(node.applicationPackage == pickerPackage && node.isEnabled && visible(node))
        check(node.className == "android.widget.TextView" ||
            node.className == "androidx.appcompat.widget.AppCompatTextView")
        val chain = mutableListOf<String>()
        var current = node.parent
        repeat(10) {
            val parent = current ?: return@repeat
            check(parent.applicationPackage == pickerPackage)
            val id = titleRouteResource(parent.resourceName)
            if (id != "NONE" && id != "OTHER") {
                check(visible(parent) && parent.visibleBounds.contains(node.visibleBounds))
                chain.add(id)
            }
            current = parent.parent
        }
        return when {
            chain == listOf("toolbar", "app_bar") && titleRouteResource(node.resourceName) == "NONE" -> "toolbar"
            chain == listOf("horizontal_breadcrumb", "app_bar") && titleRouteResource(node.resourceName) == "OTHER" ->
                "horizontal_breadcrumb"
            else -> error("qa_title_route")
        }
    }

    private fun selectedRootSnapshot(title: String): List<android.graphics.Rect> {
        check(title == QA_GOOD_TITLE || title == QA_DENIED_TITLE)
        requireDrawerProfile(DrawerProfile.CLOSED)
        val opposite = if (title == QA_GOOD_TITLE) QA_DENIED_TITLE else QA_GOOD_TITLE
        check(select(By.pkg(pickerPackage).text(opposite)).isEmpty())
        val labels = select(By.pkg(pickerPackage).text(title))
        check(labels.size == 2)
        val anchors = listOf("toolbar", "horizontal_breadcrumb", "app_bar")
        for (anchor in anchors) {
            check(resourceNodes(anchor).filter { visible(it) }.size == 1)
        }
        val roles = labels.map { titleRouteRole(it) to android.graphics.Rect(it.visibleBounds) }
        check(roles.map { it.first }.toSet() == setOf("toolbar", "horizontal_breadcrumb"))
        val toolbar = roles.single { it.first == "toolbar" }.second
        val breadcrumb = roles.single { it.first == "horizontal_breadcrumb" }.second
        check(!android.graphics.Rect.intersects(toolbar, breadcrumb))
        requireDrawerProfile(DrawerProfile.CLOSED)
        check(select(By.pkg(pickerPackage).text(opposite)).isEmpty())
        return listOf(toolbar, breadcrumb)
    }

    private fun stableSelectedRoot(title: String): List<android.graphics.Rect> {
        waitFor {
            try { selectedRootSnapshot(title); true } catch (_: Exception) { false }
        }
        val first = selectedRootSnapshot(title)
        SystemClock.sleep(250L)
        check(selectedRootSnapshot(title) == first)
        return first
    }

    private fun saveToRoot(title: String, phase: String) {
        check((title == QA_GOOD_TITLE && phase == "GOOD") || (title == QA_DENIED_TITLE && phase == "DENIED"))
        pickerObservation(phase, "INITIAL", true)
        marker(phase + "_DRAWER_BEGIN")
        pickerStep(phase, "HOLD_DRAWER_NORMALIZE") { requireClosedDrawer() }
        marker(phase + "_DRAWER_NORMALIZED")
        pickerObservation(phase, "NORMALIZED", true)
        pickerStep(phase, "HOLD_OPEN_CLICK") {
            click(By.pkg(pickerPackage).desc("Show roots"), profile = DrawerProfile.CLOSED)
        }
        marker(phase + "_OPEN_SENT")
        pickerStep(phase, "HOLD_OPEN_STATE") {
            waitFor { drawerProfile() == DrawerProfile.OPEN }
            requireDrawerProfile(DrawerProfile.OPEN)
        }
        marker(phase + "_DRAWER_OPEN")
        pickerObservation(phase, "OPEN_CONFIRMED", true)
        pickerStep(phase, "HOLD_ROOT_SCAN") { findSyntheticRoot(title, phase) }
        pickerStep(phase, "HOLD_ROOT_CLICK") {
            clickRoot(title, phase)
        }
        marker(phase + "_ROOT_TAP")
        var selected: List<android.graphics.Rect>? = null
        pickerStep(phase, "HOLD_ROOT_STATE") { selected = stableSelectedRoot(title) }
        val expectedRoute = checkNotNull(selected)
        val routeGuard: () -> Unit = { check(selectedRootSnapshot(title) == expectedRoute) }
        marker(phase + "_ROOT_TITLE_PROFILE")
        marker(phase + "_ROOT_SELECTED")
        pickerObservation(phase, "ROOT_SELECTED", true)
        pickerStep(phase, "HOLD_FILENAME") { checkFilename(routeGuard) }
        val normal = By.pkg(pickerPackage).clazz("android.widget.Button").text("Save")
        val caps = By.pkg(pickerPackage).clazz("android.widget.Button").text("SAVE")
        waitFor { device.currentPackageName == pickerPackage &&
            device.findObjects(normal).size + device.findObjects(caps).size == 1 }
        routeGuard()
        val chosen = if (select(normal).size == 1) normal else caps
        val other = if (chosen === normal) caps else normal
        val saveGuard: () -> Unit = {
            routeGuard()
            check(select(chosen).size == 1 && select(other).isEmpty())
        }
        saveGuard()
        marker(phase + "_ROOT_READY")
        click(chosen, profile = DrawerProfile.CLOSED, routeGuard = saveGuard)
        waitFor { device.currentPackageName == context.packageName }
        marker(phase + "_PICKER_RETURN")
    }

    private fun cancelPicker() {
        pickerObservation("CANCEL", "INITIAL", true)
        marker("CANCEL_DRAWER_BEGIN")
        pickerStep("CANCEL", "HOLD_DRAWER_NORMALIZE") { requireClosedDrawer() }
        marker("CANCEL_DRAWER_NORMALIZED")
        pickerObservation("CANCEL", "NORMALIZED", true)
        pickerStep("CANCEL", "HOLD_FILENAME") { checkFilename(); requireDrawerProfile(DrawerProfile.CLOSED) }
        requireDrawerProfile(DrawerProfile.CLOSED)
        check(device.pressBack())
        waitFor { device.currentPackageName == context.packageName }
        marker("CANCEL_PICKER_RETURN")
    }

    private fun resultContains(text: String) {
        // Lazy result may be below the disclosure. Poll only the owned list
        // and fixed terminal tag; never infer success from picker return.
        compose.waitUntil(25_000) {
            try {
                compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.result"))
                true
            } catch (_: AssertionError) { false }
        }
        compose.onNodeWithTag("recovery.export.result").assertIsDisplayed().assert(hasText(text, substring = true))
    }

    private fun returnToReview() {
        compose.onNodeWithTag("recovery.export.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("recovery.review.screen").assertIsDisplayed()
    }

    private fun uri(docId: String): Uri {
        check(docId == QA_GOOD_DOC || docId == QA_DENIED_DOC)
        return DocumentsContract.buildDocumentUri(QA_AUTHORITY, docId)
    }

    private fun counts(docId: String): List<Int> {
        val columns = arrayOf(QA_CREATES, QA_WRITES, QA_READS, QA_READ_OK)
        return checkNotNull(context.contentResolver.query(uri(docId), columns, null, null, null)).use { c ->
            check(c.columnNames.contentEquals(columns) && c.moveToFirst())
            columns.indices.map { i -> check(!c.isNull(i)); c.getInt(i) }.also { check(!c.moveToNext()) }
        }
    }

    @Test fun actualCompactRecoveryTwoConsentBilingualNoWrite() {
        marker("COMPACT_BODY")
        requireFresh()
        val profile = checkNotNull(InstrumentationRegistry.getArguments().getString("compactProfile"))
        val expected = when (profile) {
            "240-1" -> 240 to 1f
            "320-2" -> 320 to 2f
            "400-1" -> 400 to 1f
            else -> error("qa_compact_profile")
        }
        marker("SEED_BEGIN")
        val db = AppDatabase.get(context)
        seed(db)
        marker("SEED_COMPLETE")
        var terminalUnchanged: (() -> Unit)? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity {
                val cfg = it.resources.configuration
                check(cfg.screenWidthDp == expected.first && cfg.fontScale == expected.second &&
                    it.resources.displayMetrics.densityDpi == 360)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            compose.waitUntil(20_000) {
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                    vm.settings.value.currentVersion == "1.4.3" && vm.inventory.value.allowsRestockAfterExpiry &&
                    I18n.lang == Lang.ZH
            }
            marker("COMPACT_GEOMETRY")
            val baseline = snapshot(db)
            val fixture = RecoveryQaFixture.model()
            val canonical = fixture.encode()
            val initialPrefs = prefs()
            val languagePrefs = context.getSharedPreferences("i18n", Context.MODE_PRIVATE)
            val initialLanguage = languagePrefs.all.toMap()
            check(initialLanguage.isEmpty() || initialLanguage == mapOf("lang" to "zh"))
            val englishLanguage = mapOf("lang" to "en")
            check(context.contentResolver.persistedUriPermissions.isEmpty())
            fun unchanged(preferences: Map<String,String>, language: Map<String, *>) {
                check(languagePrefs.all == language)
                check(snapshot(db) == baseline && prefs() == preferences)
                check(runBlocking { RecoveryCapture(db).capture(fixture.appVersion, fixture.createdAt) }.contentEquals(canonical))
                check(context.contentResolver.persistedUriPermissions.isEmpty())
            }
            data class Geometry(val full: androidx.compose.ui.geometry.Rect,
                val clipped: androidx.compose.ui.geometry.Rect)
            fun geometry(node: androidx.compose.ui.semantics.SemanticsNode): Geometry {
                val p = node.positionInRoot
                val full = androidx.compose.ui.geometry.Rect(p.x, p.y,
                    p.x + node.size.width, p.y + node.size.height)
                val clipped = node.boundsInRoot
                check(full.width > 0f && full.height > 0f && clipped.width > 0f && clipped.height > 0f)
                return Geometry(full, clipped)
            }
            fun contains(outer: androidx.compose.ui.geometry.Rect, inner: androidx.compose.ui.geometry.Rect): Boolean =
                inner.left >= outer.left - 1f && inner.right <= outer.right + 1f &&
                    inner.top >= outer.top - 1f && inner.bottom <= outer.bottom + 1f
            fun fullyVisible(g: Geometry): Boolean = contains(g.clipped, g.full) && contains(g.full, g.clipped)
            fun textLayout(item: SemanticsNodeInteraction, exact: String): Geometry {
                item.assertIsDisplayed().assertTextEquals(exact)
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                item.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { action ->
                    check(action(layouts))
                }
                check(layouts.size == 1)
                val layout = layouts.single()
                check(layout.layoutInput.text.text == exact && !layout.hasVisualOverflow && layout.lineCount > 0 &&
                    (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
                val g = geometry(item.fetchSemanticsNode())
                check(kotlin.math.abs(g.full.width - layout.size.width) <= 1f &&
                    kotlin.math.abs(g.full.height - layout.size.height) <= 1f)
                return g
            }
            fun actionBounds(tag: String, exact: String): androidx.compose.ui.geometry.Rect {
                val action = compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                val g = geometry(action.fetchSemanticsNode())
                check(fullyVisible(g) && g.clipped.width >= 108f && g.clipped.height >= 108f)
                val matcher = hasText(exact) and hasAnyAncestor(hasTestTag(tag))
                compose.onAllNodes(matcher, useUnmergedTree = true).assertCountEquals(1)
                val label = textLayout(compose.onNode(matcher, useUnmergedTree = true), exact)
                check(fullyVisible(label) && contains(g.clipped, label.full))
                return g.clipped
            }
            fun disclose(english: Boolean, preferences: Map<String,String>) {
                val phase = if (english) "EN" else "ZH"
                val expectedLanguage = if (english) englishLanguage else initialLanguage
                compose.onNodeWithTag("settings.recovery.review").performScrollTo().assertIsDisplayed().performClick()
                compose.onNodeWithTag("recovery.review.screen").assertIsDisplayed()
                compose.onNodeWithTag("recovery.review.list").performScrollToNode(hasTestTag("recovery.review.export"))
                compose.onNodeWithTag("recovery.review.export").assertIsEnabled().performClick()
                compose.onNodeWithTag("recovery.export.screen").assertIsDisplayed()
                val list = compose.onNodeWithTag("recovery.export.list").assertIsDisplayed()
                val closeText = if (english) "Cancel" else "取消"
                val chooseText = if (english) "Choose document location" else "选择文件位置"
                val fixedClose = actionBounds("recovery.export.close", closeText)
                val fixedViewport = geometry(list.fetchSemanticsNode()).clipped
                fun checkFixed() {
                    check(device.currentPackageName == context.packageName)
                    check(actionBounds("recovery.export.close", closeText) == fixedClose)
                    check(geometry(list.fetchSemanticsNode()).clipped == fixedViewport)
                }
                fun reachText(tag: String, exact: String) {
                    val matcher = hasTestTag(tag)
                    list.performScrollToNode(matcher)
                    compose.onAllNodes(matcher).assertCountEquals(1)
                    val item = compose.onNode(matcher)
                    item.performScrollTo()
                    checkFixed()
                    fun read(): Geometry {
                        compose.onAllNodes(matcher).assertCountEquals(1)
                        val g = textLayout(item, exact)
                        check(contains(fixedViewport, g.clipped))
                        check(kotlin.math.abs(g.clipped.left - g.full.left) <= 1f &&
                            kotlin.math.abs(g.clipped.right - g.full.right) <= 1f)
                        checkFixed()
                        return g
                    }
                    var observed = read()
                    if (observed.full.height <= fixedViewport.height + 1f) {
                        check(fullyVisible(observed) && contains(fixedViewport, observed.full))
                        return
                    }
                    val fullHeight = observed.full.height
                    fun first(g: Geometry) = (g.clipped.top - g.full.top).coerceIn(0f, fullHeight)
                    fun last(g: Geometry) = (g.clipped.bottom - g.full.top).coerceIn(0f, fullHeight)
                    fun step(delta: Float): Geometry {
                        check(delta.isFinite() && kotlin.math.abs(delta) > 0f &&
                            kotlin.math.abs(delta) <= fixedViewport.height * 0.45f)
                        checkFixed()
                        list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) {
                            action -> check(action(0f, delta))
                        }
                        compose.waitForIdle()
                        val next = read()
                        check(kotlin.math.abs(next.full.height - fullHeight) <= 1f)
                        check(first(next) <= last(observed) + 1f && first(observed) <= last(next) + 1f)
                        return next
                    }
                    var steps = 0
                    while (first(observed) > 1f) {
                        check(++steps <= 16)
                        val prior = first(observed)
                        observed = step(-minOf(prior, fixedViewport.height * 0.4f))
                        check(first(observed) < prior - 0.25f)
                    }
                    check(first(observed) <= 1f)
                    steps = 0
                    while (last(observed) < fullHeight - 1f) {
                        check(++steps <= 16)
                        val prior = last(observed)
                        observed = step(minOf(fullHeight - prior, fixedViewport.height * 0.4f))
                        check(last(observed) > prior + 0.25f)
                    }
                    check(last(observed) >= fullHeight - 1f)
                }
                reachText("recovery.export.title", if (english) "Save recovery document" else "保存恢复文档")
                val disclosures = listOf(
                Triple("scope", "保存当前库存逻辑数据：商品、全部出入库流水、备注、保留的零库存与已删除记录、分类、规则、表单及条码备忘和编号序列。图片位置引用可能也会包含；不含实际图片、应用设置或独立凭据存储。", "This saves current logical inventory data: items, all stock history, notes, retained zero-stock and deleted records, categories, rules, form and barcode memos, and ID sequences. Image location references may be included; actual images, app preferences and separate credential stores are not included."),
                Triple("privacy", "文件未加密、未脱敏，记录文字可能含私密或类似凭据的信息。请选择可信位置，妥善保管；所选文件提供方可能上传至云端，能访问文件的人可阅读。", "The file is unencrypted and unredacted. Record text may contain sensitive or credential-like information. Choose a trusted location and keep it private; the selected document provider may upload it to the cloud, and anyone with access can read it."),
                Triple("limits", "选定位置并返回本页后，还需要再次确认才会读取快照并写入。上限 8 MiB、10 万行、每个文字字段 64 KiB，超限或无效时不会截断导出。", "After choosing a location, return here and confirm again before capturing or writing the snapshot. Limits: 8 MiB, 100,000 rows, 64 KiB per text field. Invalid or oversized data is not silently truncated."),
                Triple("restore", "仅用于保存数据，目前不支持导入或恢复。这不是可恢复备份的证明，不能迁移旧版。请保留旧版及数据。", "For preservation only. Import and restore are not supported yet. This is not proof of a restorable backup and cannot migrate the old edition. Keep the old app and its data."),
                Triple("partial", "取消、离开或失败可能留下空文件、未完成文件。仅在本次写入及回读校验成功后，才能视为已完成的导出；仍不能证明长期保存或可安全恢复。", "Cancelling, leaving or failure may leave an empty or partial file. Treat the export as completed only after this attempt reports successful write and readback; that does not prove durable storage or safe restoration.")
                )
                for ((tag, zh, en) in disclosures) {
                    val itemTag = "recovery.export.$tag"
                    reachText(itemTag, if (english) en else zh)
                }
                marker(phase + "_DISCLOSURE_TEXT")
                list.performScrollToNode(hasTestTag("recovery.export.choose"))
                compose.onNodeWithTag("recovery.export.choose").performScrollTo()
                checkFixed()
                val choose = actionBounds("recovery.export.choose", chooseText)
                val close = actionBounds("recovery.export.close", closeText)
                check(close == fixedClose)
                val page = compose.onNodeWithTag("recovery.export.screen").fetchSemanticsNode().boundsInRoot
                val listBounds = list.fetchSemanticsNode().boundsInRoot
                check(choose.left >= listBounds.left && choose.right <= listBounds.right &&
                    choose.top >= listBounds.top && choose.bottom <= listBounds.bottom &&
                    close.left >= page.left && close.right <= page.right && close.top >= page.top && close.bottom <= page.bottom &&
                    choose.bottom <= close.top)
                compose.onNodeWithTag("recovery.export.choose").assert(hasText(
                    if (english) "Choose document location" else "选择文件位置"))
                compose.onNodeWithTag("recovery.export.close").assert(hasText(if (english) "Cancel" else "取消"))
                check(device.currentPackageName == context.packageName)
                checkFixed()
                marker(phase + "_COMPACT_ACTIONS")
                val pickerPhase = if (english) "DENIED" else "GOOD"
                val rootTitle = if (english) QA_DENIED_TITLE else QA_GOOD_TITLE
                val docId = if (english) QA_DENIED_DOC else QA_GOOD_DOC
                marker(pickerPhase + "_DISCLOSURE")
                compose.onNodeWithTag("recovery.export.choose").assertIsDisplayed().assertIsEnabled().performClick()
                waitFor { device.currentPackageName == pickerPackage }
                checkFilename()
                marker(pickerPhase + "_PICKER_VISIBLE")
                saveToRoot(rootTitle, pickerPhase)
                // Same actual route, now a separate explicit confirmation.
                // Do not tap it in geometry/no-write acceptance.
                compose.waitUntil(25_000) {
                    try {
                        list.performScrollToNode(hasTestTag("recovery.export.confirm"))
                        true
                    } catch (_: AssertionError) { false }
                }
                checkFixed()
                reachText("recovery.export.confirm.notice", if (english)
                    "Location selected. Inventory data has not been read or written for this export. The picker may have created an empty document. Only the button below writes unencrypted data to this selected document."
                else "已返回所选位置，尚未为本次导出读取或写入库存数据。系统可能已创建空文件。只有再次点击下方按钮，才会向本次选择的文档写入未加密数据。")
                list.performScrollToNode(hasTestTag("recovery.export.confirm"))
                compose.onNodeWithTag("recovery.export.confirm").performScrollTo()
                checkFixed()
                val confirmText = if (english) "Write selected document now" else "现在写入所选文档"
                val confirm = actionBounds("recovery.export.confirm", confirmText)
                val closeAfter = actionBounds("recovery.export.close", closeText)
                check(closeAfter == fixedClose && contains(fixedViewport, confirm) &&
                    contains(page, closeAfter) && confirm.bottom <= closeAfter.top)
                compose.onNodeWithTag("recovery.export.confirm").assert(hasText(confirmText))
                compose.onAllNodesWithTag("recovery.export.choose").assertCountEquals(0)
                compose.onAllNodesWithTag("recovery.export.result").assertCountEquals(0)
                check(counts(docId) == listOf(1,0,0,0))
                unchanged(preferences, expectedLanguage)
                checkFixed()
                marker(phase + "_CONFIRM_MEASURED_ZERO_IO")
                compose.onNodeWithTag("recovery.export.close").performClick()
                compose.onNodeWithTag("recovery.review.screen").assertIsDisplayed()
                compose.onAllNodesWithTag("recovery.export.screen").assertCountEquals(0)
                check(device.currentPackageName == context.packageName)
                unchanged(preferences, expectedLanguage)
                marker(phase + "_CANCEL_UNCHANGED")
                compose.onNodeWithTag("recovery.review.close").assertIsDisplayed().performClick()
            }
            unchanged(initialPrefs, initialLanguage)
            marker("COMPACT_BASELINE")
            val stats = hasText("统计") and tabRole()
            compose.onAllNodes(stats).assertCountEquals(1)
            compose.onNode(stats).performClick().assertIsSelected()
            val settings = hasContentDescription("设置") and buttonRole()
            compose.waitUntil(15_000) { compose.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
            compose.onNode(settings).performClick()
            disclose(false, initialPrefs)
            val lang = compose.onNodeWithText("中文").performScrollTo().assertIsDisplayed()
            lang.performClick()
            compose.waitUntil(10_000) { I18n.lang == Lang.EN &&
                languagePrefs.all == englishLanguage &&
                runCatching { "i18n.xml" in prefs() && prefs()["i18n.xml"] != initialPrefs["i18n.xml"] }.getOrDefault(false) }
            val englishPrefs = prefs()
            check(languagePrefs.all == englishLanguage)
            check(englishPrefs.filterKeys { it != "i18n.xml" } == initialPrefs.filterKeys { it != "i18n.xml" })
            marker("COMPACT_LANGUAGE_SWITCH")
            disclose(true, englishPrefs)
            unchanged(englishPrefs, englishLanguage)
            marker("COMPACT_SOURCE_PREFS_UNCHANGED")
            terminalUnchanged = { unchanged(englishPrefs, englishLanguage) }
        }
        checkNotNull(terminalUnchanged).invoke()
        marker("COMPACT_POST_CLOSE_UNCHANGED")
    }
}
