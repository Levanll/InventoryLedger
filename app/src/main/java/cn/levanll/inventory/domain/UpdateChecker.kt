package cn.levanll.inventory.domain

import android.content.Context

/**
 * The original-package edition has no configured, independently trusted update channel yet.
 * There is deliberately no HTTP client, descriptor pin, guessed URL, or
 * fallback to a legacy release. Enabling the channel later requires the
 * reviewed strict update descriptor and signer-pinned download verification.
 */
internal object NextUpdateChannel {
    const val EXPECTED_PACKAGE_NAME = "cn.levanll.inventory"
    val available: Boolean get() = false
}

class UpdateChecker internal constructor() {
    // Keep the caller interface while the channel is unconfigured. No context
    // or consent preferences are read or written.
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    val channelAvailable: Boolean get() = NextUpdateChannel.available
    fun consentState(): Boolean? = false
    fun isEnabled(): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun setEnabled(enabled: Boolean) = Unit

    @Suppress("UNUSED_PARAMETER")
    suspend fun check(force: Boolean = false): UpdateInfo? = null
}

/** Reserved UI model; unconfigured original-package updater never produces an instance. */
data class UpdateInfo(
    val version: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val notes: String
)
