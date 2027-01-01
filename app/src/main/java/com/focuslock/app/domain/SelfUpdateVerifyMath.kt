package com.focuslock.app.domain

import java.util.Locale

data class SelfUpdateCandidateInfo(
    val packageName: String?,
    val longVersionCode: Long,
    val versionName: String?,
    val signingCertSha256Hex: Set<String>
)

data class InstalledSelfInfo(
    val packageName: String = SelfUpdateVerifyMath.EXPECTED_PACKAGE_NAME,
    val longVersionCode: Long,
    val versionName: String?,
    val signingCertSha256Hex: Set<String>
)

enum class SelfUpdateRejectReason {
    SELF_UPDATE_LOCKED,
    PACKAGE_MISMATCH,
    SIGNING_CERT_MISMATCH,
    DOWNGRADE_VERSION_CODE,
    DOWNGRADE_VERSION_NAME,
    INVALID_APK
}

data class SelfUpdateVerifyResult(
    val allowed: Boolean,
    val rejectReason: SelfUpdateRejectReason? = null,
    val message: String
)

/**
 * Pure-JVM verification and anti-downgrade math for FocusLock in-app self-updates.
 * Zero `android.*` dependencies.
 */
object SelfUpdateVerifyMath {

    const val EXPECTED_PACKAGE_NAME: String = "com.focuslock.app"
    const val DOWNGRADE_BLOCKED_MESSAGE: String =
        "Downgrade blocked: APK version is older than installed FocusLock."

    fun verifySelfUpdate(
        candidate: SelfUpdateCandidateInfo?,
        installed: InstalledSelfInfo,
        isSelfUpdateLockArmed: Boolean
    ): SelfUpdateVerifyResult {
        if (isSelfUpdateLockArmed) {
            return SelfUpdateVerifyResult(
                allowed = false,
                rejectReason = SelfUpdateRejectReason.SELF_UPDATE_LOCKED,
                message = "FocusLock Self-Update Lock is armed. Wait for its cooldown to expire."
            )
        }
        if (candidate == null) {
            return SelfUpdateVerifyResult(
                allowed = false,
                rejectReason = SelfUpdateRejectReason.INVALID_APK,
                message = "Unable to read APK metadata."
            )
        }
        val candidatePkg = candidate.packageName?.trim().orEmpty()
        if (candidatePkg != EXPECTED_PACKAGE_NAME || candidatePkg != installed.packageName) {
            return SelfUpdateVerifyResult(
                allowed = false,
                rejectReason = SelfUpdateRejectReason.PACKAGE_MISMATCH,
                message = "Rejected: APK package '$candidatePkg' does not match $EXPECTED_PACKAGE_NAME."
            )
        }

        val candidateCerts = normalizeCertSet(candidate.signingCertSha256Hex)
        val installedCerts = normalizeCertSet(installed.signingCertSha256Hex)
        if (candidateCerts.isEmpty() || installedCerts.isEmpty() || candidateCerts != installedCerts) {
            return SelfUpdateVerifyResult(
                allowed = false,
                rejectReason = SelfUpdateRejectReason.SIGNING_CERT_MISMATCH,
                message = "Rejected: APK signing certificate SHA-256 does not match installed FocusLock."
            )
        }

        if (candidate.longVersionCode < installed.longVersionCode) {
            return SelfUpdateVerifyResult(
                allowed = false,
                rejectReason = SelfUpdateRejectReason.DOWNGRADE_VERSION_CODE,
                message = DOWNGRADE_BLOCKED_MESSAGE
            )
        }

        if (candidate.longVersionCode == installed.longVersionCode) {
            val nameComparison = compareSemanticVersionNames(candidate.versionName, installed.versionName)
            if (nameComparison < 0) {
                return SelfUpdateVerifyResult(
                    allowed = false,
                    rejectReason = SelfUpdateRejectReason.DOWNGRADE_VERSION_NAME,
                    message = DOWNGRADE_BLOCKED_MESSAGE
                )
            }
        }

        return SelfUpdateVerifyResult(
            allowed = true,
            rejectReason = null,
            message = "Verified FocusLock update (v${candidate.versionName ?: "?"} / code ${candidate.longVersionCode})."
        )
    }

    /**
     * Compares semantic version names (e.g. `1.4` vs `1.5`, `0.4.0-M4A` vs `0.4.0-M18A`, `1.10` vs `1.2`).
     * Returns `< 0` if [candidate] is older than [installed], `0` if equal, `> 0` if newer.
     */
    fun compareSemanticVersionNames(candidate: String?, installed: String?): Int {
        val left = candidate?.trim().orEmpty()
        val right = installed?.trim().orEmpty()
        if (left == right) return 0
        if (left.isEmpty()) return -1
        if (right.isEmpty()) return 1

        val leftParts = splitCoreAndPreRelease(left)
        val rightParts = splitCoreAndPreRelease(right)

        val leftNums = parseNumericCore(leftParts.first)
        val rightNums = parseNumericCore(rightParts.first)
        val maxLen = maxOf(leftNums.size, rightNums.size)
        for (i in 0 until maxLen) {
            val l = if (i < leftNums.size) leftNums[i] else 0L
            val r = if (i < rightNums.size) rightNums[i] else 0L
            if (l != r) return l.compareTo(r)
        }

        val leftPre = leftParts.second
        val rightPre = rightParts.second
        if (leftPre == null && rightPre == null) return 0
        if (leftPre == null) return 1
        if (rightPre == null) return -1
        return compareAlphaNumericNatural(leftPre.lowercase(Locale.US), rightPre.lowercase(Locale.US))
    }

    private fun normalizeCertSet(certs: Set<String>): Set<String> =
        certs.mapNotNull { raw ->
            val cleaned = raw.trim().replace(":", "").lowercase(Locale.US)
            cleaned.takeIf { it.isNotEmpty() }
        }.toSet()

    private fun splitCoreAndPreRelease(version: String): Pair<String, String?> {
        val noBuildMeta = version.substringBefore('+')
        val dashIdx = noBuildMeta.indexOf('-')
        return if (dashIdx < 0) {
            noBuildMeta to null
        } else {
            val core = noBuildMeta.substring(0, dashIdx)
            val pre = noBuildMeta.substring(dashIdx + 1).takeIf { it.isNotEmpty() }
            core to pre
        }
    }

    private fun parseNumericCore(core: String): List<Long> {
        val cleaned = core.trim().removePrefix("v").removePrefix("V")
        if (cleaned.isEmpty()) return listOf(0L)
        return cleaned.split('.').map { segment ->
            val digits = segment.takeWhile { it.isDigit() }
            digits.toLongOrNull() ?: 0L
        }
    }

    private fun compareAlphaNumericNatural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val startA = i
                while (i < a.length && a[i].isDigit()) i++
                val startB = j
                while (j < b.length && b[j].isDigit()) j++
                val numA = a.substring(startA, i).toLongOrNull() ?: 0L
                val numB = b.substring(startB, j).toLongOrNull() ?: 0L
                if (numA != numB) return numA.compareTo(numB)
            } else {
                if (ca != cb) return ca.compareTo(cb)
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }

    const val CHROME_DOWNLOAD_RESTRICTIONS_NONE: Int = 0
    const val CHROME_DOWNLOAD_RESTRICTIONS_DANGEROUS: Int = 1
    const val CHROME_DOWNLOAD_RESTRICTIONS_MALICIOUS_ONLY: Int = 4

    const val GITHUB_ARTIFACT_DOWNLOAD_EXEMPTIONS_JSON: String =
        "[{\"domains\":[\"github.com\",\"githubusercontent.com\"],\"file_extension\":\"apk\"}," +
            "{\"domains\":[\"github.com\",\"githubusercontent.com\"],\"file_extension\":\"zip\"}]"

    /**
     * Computes Chrome's `DownloadRestrictions` integer and optional
     * `ExemptDomainFileTypePairsFromFileTypeDownloadWarnings` JSON string.
     *
     * Rules:
     * - When both Global Install Lock and Block APK Sideloading are OFF, never block `.apk` downloads (`0`).
     * - When FocusLock Self-Update Lock is OFF (even while Global Install Lock / Sideload Lock is ON),
     *   use `4` (block Safe Browsing malware only — Chrome ignores domain exemptions under `1`/`2`/`3`)
     *   paired with GitHub Actions exemptions (`github.com`, `githubusercontent.com` for `apk` & `zip`).
     * - Only enforce `1` (block dangerous file types including `.apk`) when Install/Sideload Lock is ON
     *   AND FocusLock Self-Update Lock is also ON.
     */
    fun computeChromeDownloadPolicy(
        globalInstallLockArmed: Boolean,
        unknownSourcesLockArmed: Boolean,
        selfUpdateLockArmed: Boolean
    ): ChromeDownloadPolicySpec {
        val installOrSideloadLocked = globalInstallLockArmed || unknownSourcesLockArmed
        if (!installOrSideloadLocked) {
            return ChromeDownloadPolicySpec(
                downloadRestrictions = CHROME_DOWNLOAD_RESTRICTIONS_NONE,
                exemptDomainFileTypePairsJson = if (!selfUpdateLockArmed) GITHUB_ARTIFACT_DOWNLOAD_EXEMPTIONS_JSON else null
            )
        }
        if (!selfUpdateLockArmed) {
            return ChromeDownloadPolicySpec(
                downloadRestrictions = CHROME_DOWNLOAD_RESTRICTIONS_MALICIOUS_ONLY,
                exemptDomainFileTypePairsJson = GITHUB_ARTIFACT_DOWNLOAD_EXEMPTIONS_JSON
            )
        }
        return ChromeDownloadPolicySpec(
            downloadRestrictions = CHROME_DOWNLOAD_RESTRICTIONS_DANGEROUS,
            exemptDomainFileTypePairsJson = null
        )
    }
}

data class ChromeDownloadPolicySpec(
    val downloadRestrictions: Int,
    val exemptDomainFileTypePairsJson: String?
)
