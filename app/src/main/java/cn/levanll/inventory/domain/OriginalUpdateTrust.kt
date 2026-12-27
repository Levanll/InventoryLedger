package cn.levanll.inventory.domain

import java.net.URI
import java.security.MessageDigest

/**
 * Pure original-package update admission. Not connected to UpdateChecker.
 * Metadata is a typed boundary: a future bounded REST decoder must reject
 * duplicate/ambiguous/malformed critical fields before creating these values.
 * No HTTP, storage, consent, APK parsing, or installer is implemented here.
 */
internal object OriginalUpdateTrust {
    const val PACKAGE = "cn.levanll.inventory"
    const val SIGNER = "8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd"
    const val LATEST_URL = "https://api.github.com/repos/Levanll/InventoryLedger/releases/latest"
    const val DESCRIPTOR_NAME = "inventoryledger-release.json"
    const val MAX_DESCRIPTOR_BYTES = 4096
    const val MAX_APK_BYTES = 64L * 1024 * 1024
    private const val BASE = "https://github.com/Levanll/InventoryLedger/releases/download/"
    private const val CDN = "release-assets.githubusercontent.com"
    private val versionPattern = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val descriptorPattern = Regex(
        """\{"schema":1,"package":"cn\.levanll\.inventory","version":"([^"]+)","versionCode":([1-9][0-9]{0,9}),"tag":"([^"]+)","sourceCommit":"([0-9a-f]{40})","apk":"([^"]+)","bytes":([1-9][0-9]{0,8}),"sha256":"([0-9a-f]{64})","signerSha256":"([0-9a-f]{64})"\}\n"""
    )

    data class Asset(
        val id: Long,
        val name: String,
        val state: String,
        val bytes: Long,
        val digest: String,
        val browserDownloadUrl: String
    )

    data class Release(
        val tag: String,
        val draft: Boolean,
        val prerelease: Boolean,
        val assets: List<Asset>
    )

    data class Descriptor(
        val version: String,
        val code: Int,
        val sourceCommit: String,
        val apkName: String,
        val bytes: Long,
        val sha256: String
    )

    /** Admission only; sourceCommit is a publication assertion, not device provenance proof. */
    data class Candidate(val descriptor: Descriptor, val apkUrl: String)

    // Mockable transport boundary. The future implementation must independently enforce
    // strict body caps before buffering, timeouts, normal TLS verification, no redirects
    // except through this policy, and no auth/cookies, logging or query persistence.
    data class DescriptorResponse(val status: Int, val location: String?, val body: ByteArray)
    fun interface DescriptorTransport {
        fun get(url: String, maxBytes: Int): DescriptorResponse
    }

    private fun parts(version: String): List<Int>? =
        versionPattern.matchEntire(version)?.groupValues?.drop(1)?.map { it.toInt() }

    private fun newer(candidate: String, installed: String): Boolean {
        val a = parts(candidate) ?: return false
        val b = parts(installed) ?: return false
        for (i in 0..2) {
            if (a[i] != b[i]) return a[i] > b[i]
        }
        return false
    }

    private fun canonicalUrl(tag: String, name: String) = "$BASE$tag/$name"
    private fun apkName(version: String) = "InventoryLedger-$version.apk"

    private fun parse(bytes: ByteArray): Descriptor? {
        if (bytes.size !in 1..MAX_DESCRIPTOR_BYTES ||
            bytes.any { b -> val c = b.toInt() and 255; c != 10 && c !in 32..126 }) return null
        val groups = descriptorPattern.matchEntire(bytes.toString(Charsets.US_ASCII))?.groupValues ?: return null
        val version = groups[1]
        val code = groups[2].toIntOrNull() ?: return null
        val size = groups[6].toLongOrNull() ?: return null
        if (parts(version) == null || code !in 1..2_100_000_000 || groups[3] != "v$version" ||
            groups[4] == "0".repeat(40) || groups[5] != apkName(version) ||
            size !in 1L..MAX_APK_BYTES || groups[8] != SIGNER) return null
        return Descriptor(version, code, groups[4], groups[5], size, groups[7])
    }

    private fun validAsset(asset: Asset, tag: String, name: String, cap: Long): Boolean =
        asset.id > 0 && asset.name == name && asset.state == "uploaded" &&
            asset.bytes in 1L..cap && asset.digest.startsWith("sha256:") &&
            hashPattern.matches(asset.digest.removePrefix("sha256:")) &&
            asset.browserDownloadUrl == canonicalUrl(tag, name)

    /**
     * One absolute HTTPS CDN hop only from the already canonical asset URL.
     * The CDN hostname is documented by GitHub; its path is not an identity pin.
     * Every eventual asset body must still satisfy exact size/hash independently.
     * Unknown URL shapes fail closed, not fall back or acquire new trust.
     */
    internal fun admittedAssetRedirect(location: String): Boolean {
        if (location.length !in 1..8192 ||
            location.any { it.code !in 33..126 || it == '\\' }) return false
        val uri = try { URI(location) } catch (_: java.net.URISyntaxException) { return false }
        val path = uri.rawPath ?: return false
        val query = uri.rawQuery ?: return false
        return uri.scheme == "https" && uri.rawAuthority == CDN && uri.host == CDN &&
            uri.rawUserInfo == null && uri.port == -1 && uri.rawFragment == null &&
            path.matches(Regex("/github-production-release-asset-2e65be/[1-9][0-9]{0,19}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) &&
            query.isNotEmpty()
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val alphabet = "0123456789abcdef"
        return buildString(64) {
            for (byte in digest) {
                val value = byte.toInt() and 255
                append(alphabet[value ushr 4])
                append(alphabet[value and 15])
            }
        }
    }

    /**
     * Invalid release/descriptor yields null; transport exceptions propagate, including
     * cancellation. Caller must treat failure as unavailable, never as permission.
     */
    fun inspect(
        installedPackage: String,
        installedVersion: String,
        installedCode: Int,
        release: Release,
        transport: DescriptorTransport
    ): Candidate? {
        if (installedPackage != PACKAGE || installedCode !in 1..2_100_000_000 ||
            release.draft || release.prerelease || !release.tag.startsWith("v")) return null
        val version = release.tag.removePrefix("v")
        if (!newer(version, installedVersion)) return null
        // All admission checks use the same detached asset snapshot.
        val assets = release.assets.toList()
        if (assets.size != 2) return null
        val apk = assets.singleOrNull { it.name == apkName(version) } ?: return null
        val descriptor = assets.singleOrNull { it.name == DESCRIPTOR_NAME } ?: return null
        if (apk.id == descriptor.id || !validAsset(apk, release.tag, apkName(version), MAX_APK_BYTES) ||
            !validAsset(descriptor, release.tag, DESCRIPTOR_NAME, MAX_DESCRIPTOR_BYTES.toLong())) return null
        var response = transport.get(descriptor.browserDownloadUrl, MAX_DESCRIPTOR_BYTES)
        if (response.status == 302) {
            val location = response.location ?: return null
            if (response.body.isNotEmpty() || !admittedAssetRedirect(location)) return null
            response = transport.get(location, MAX_DESCRIPTOR_BYTES)
        }
        if (response.status != 200 || response.location != null ||
            response.body.size.toLong() != descriptor.bytes) return null
        // Copy once after the small exact size bound; hash and parse the same owned bytes.
        val bytes = response.body.copyOf()
        if (sha256(bytes) != descriptor.digest.removePrefix("sha256:")) return null
        val parsed = parse(bytes) ?: return null
        if (parsed.version != version || parsed.code <= installedCode ||
            parsed.apkName != apk.name || parsed.bytes != apk.bytes ||
            parsed.sha256 != apk.digest.removePrefix("sha256:")) return null
        return Candidate(parsed, apk.browserDownloadUrl)
    }
}
