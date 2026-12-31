package cn.levanll.inventory.qa

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Button
import android.widget.LinearLayout

/**
 * Debug-only synthetic harness. It exercises the real Android system picker
 * with a test-only initial root, not the production Settings or trust route.
 * No production source or signer logic calls this class.
 */
class RecoverySafPickerHarness : Activity() {
    data class Picked(val code: Int, val data: Intent?)
    @Volatile var picked: Picked? = null
        private set
    @Volatile var saveRequested = false
        private set
    lateinit var chooseButton: Button
        private set
    lateinit var saveButton: Button
        private set
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chooseButton = Button(this).apply {
            text = "QA choose location"
            setOnClickListener {
                check(picked == null && !saveRequested)
                isEnabled = false
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "InventoryLedger-recovery-qa.json")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    // Test fixture starting root only; actual DocumentsUI
                    // creates the document and issues genuine URI grants.
                    putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(
                        "cn.levanll.inventory.test.qa.recovery.docs", "qa-root"))
                }, 23)
            }
        }
        saveButton = Button(this).apply {
            text = "QA save now"
            isEnabled = false
            setOnClickListener {
                check(picked?.code == RESULT_OK && !saveRequested)
                saveRequested = true
                isEnabled = false
            }
        }
        box.addView(chooseButton)
        box.addView(saveButton)
        setContentView(box)
    }
    @Deprecated("QA legacy Activity result only")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        check(requestCode == 23 && picked == null)
        picked = Picked(resultCode, data)
        saveButton.isEnabled = resultCode == RESULT_OK
    }
}
