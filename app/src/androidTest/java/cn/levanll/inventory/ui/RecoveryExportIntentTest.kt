package cn.levanll.inventory.ui

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Actual framework Intent contract only; does not open a picker, DB or file. */
class RecoveryExportIntentTest {
    @Test fun exactCreateDocumentOpenableJsonWithoutPathOrGrantPersistenceRequest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = CreateRecoveryDocument().createIntent(context, RECOVERY_DOCUMENT_FILENAME)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals("application/json", intent.type)
        assertEquals(setOf(Intent.CATEGORY_OPENABLE), intent.categories)
        assertEquals("inventoryledger-recovery-v1.json", intent.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(setOf(Intent.EXTRA_TITLE), intent.extras?.keySet())
        assertNull(intent.data)
        assertNull(intent.clipData)
        assertNull(intent.component)
        assertNull(intent.`package`)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }
}
