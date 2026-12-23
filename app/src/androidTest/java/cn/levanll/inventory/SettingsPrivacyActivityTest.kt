package cn.levanll.inventory

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import org.junit.Rule
import org.junit.Test

class SettingsPrivacyActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun disclosureVisibleInBothLanguagesWithoutStockWrites() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34)
        val ctx = inst.targetContext
        val prefs = ctx.getSharedPreferences("update_check", Context.MODE_PRIVATE)
        check(!prefs.contains("enabled") && !prefs.contains("last_check_at"))
        check(!ctx.getSharedPreferences("i18n", Context.MODE_PRIVATE).contains("lang"))
        fun counts(): Pair<Long, Long> {
            val sql = AppDatabase.get(ctx).openHelper.readableDatabase
            fun count(table: String): Long = sql.query("SELECT COUNT(*) FROM " + table).use {
                check(it.moveToFirst()); it.getLong(0)
            }
            return count("item") to count("stock_record")
        }
        fun unique(matcher: SemanticsMatcher): SemanticsNodeInteraction {
            compose.onAllNodes(matcher).assertCountEquals(1)
            return compose.onNode(matcher)
        }
        fun visibleText(value: String) {
            unique(hasText(value)).performScrollTo().assertIsDisplayed().assertTextEquals(value)
        }
        val zhNetwork = "更新检查向 GitHub 查询版本；联网查条码时向商品信息服务发送条码。服务方可看到常规网络请求信息（如 IP 地址）。"
        val zhBackup = "库存数据保存在本地。应用内不提供备份、导出或恢复功能，也关闭了 Android 系统云备份。部分 Android 12 或更高版本设备仍可能支持系统换机迁移。清除应用数据、卸载或更换手机时，请不要假定数据会保留。"
        val enNetwork = "Update checks query GitHub; online barcode lookup sends the barcode to product information services. Providers can see ordinary network request information, such as the IP address."
        val enBackup = "Inventory data is stored locally. The app offers no backup, export or restore feature and opts out of Android cloud backup. Some devices running Android 12 or later may still support system device-to-device transfer. Do not assume your data will be kept if you clear app data, uninstall the app, or switch phones."
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.runOnIdle { check(I18n.lang == Lang.ZH) }
            val decline = hasText("不允许") or hasText("Don't allow")
            compose.waitUntil(15000) { compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 }
            compose.onNode(decline).performClick()
            compose.waitUntil(15000) { prefs.contains("enabled") && !prefs.getBoolean("enabled", true) }
            unique(hasText("统计") and hasClickAction()).performClick()
            unique(hasText("统计") and isSelected()).assertIsSelected()
            unique(hasText("⋯") and hasClickAction()).assertIsDisplayed().performClick()
            unique(hasText("设置")).assertIsDisplayed()
            val before = counts()
            check(before == (0L to 0L))
            visibleText(zhNetwork)
            visibleText(zhBackup)
            Log.i("InvPrivacyQa", "SETTINGS_PRIVACY_ZH_VISIBLE")
            unique(hasText("中文") and hasClickAction()).performScrollTo().performClick()
            unique(hasText("Settings")).assertIsDisplayed()
            visibleText(enNetwork)
            visibleText(enBackup)
            compose.onNodeWithText(zhBackup).assertDoesNotExist()
            Log.i("InvPrivacyQa", "SETTINGS_PRIVACY_EN_VISIBLE")
            unique(hasText("English") and hasClickAction()).performScrollTo().performClick()
            unique(hasText("设置")).assertIsDisplayed()
            visibleText(zhBackup)
            compose.onNodeWithText(enBackup).assertDoesNotExist()
            unique(hasContentDescription("返回") and hasClickAction()).assertIsDisplayed().performClick()
            unique(hasText("统计") and isSelected()).assertIsSelected()
            check(counts() == before)
            check(!prefs.getBoolean("enabled", true) && !prefs.contains("last_check_at"))
            Log.i("InvPrivacyQa", "SETTINGS_PRIVACY_NO_STOCK_WRITES_UPDATE_DISABLED")
        }
    }
}
