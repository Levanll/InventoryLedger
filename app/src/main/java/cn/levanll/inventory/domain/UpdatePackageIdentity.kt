package cn.levanll.inventory.domain

internal data class UpdatePackageIdentity(val packageName: String?, val versionCode: Long)

/** Compare Android package codes, never release display names. */
internal fun isExpectedNewerUpdate(
    expectedPackageName: String,
    installed: UpdatePackageIdentity?,
    archive: UpdatePackageIdentity?
): Boolean {
    if (expectedPackageName.isBlank() || installed == null || archive == null) return false
    return installed.packageName == expectedPackageName &&
        archive.packageName == expectedPackageName &&
        installed.versionCode > 0L && archive.versionCode > installed.versionCode
}
