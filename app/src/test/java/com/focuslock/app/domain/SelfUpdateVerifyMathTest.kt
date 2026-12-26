package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfUpdateVerifyMathTest {

    private val validCert = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
    private val otherCert = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"

    private val installed = InstalledSelfInfo(
        packageName = "com.focuslock.app",
        longVersionCode = 1010L,
        versionName = "1.5",
        signingCertSha256Hex = setOf(validCert)
    )

    @Test
    fun reject_whenPackageNameMismatches() {
        val candidate = SelfUpdateCandidateInfo(
            packageName = "com.evil.spoof",
            longVersionCode = 1020L,
            versionName = "2.0",
            signingCertSha256Hex = setOf(validCert)
        )
        val res = SelfUpdateVerifyMath.verifySelfUpdate(candidate, installed, isSelfUpdateLockArmed = false)
        assertFalse(res.allowed)
        assertEquals(SelfUpdateRejectReason.PACKAGE_MISMATCH, res.rejectReason)
    }

    @Test
    fun reject_whenSigningCertMismatches() {
        val candidate = SelfUpdateCandidateInfo(
            packageName = "com.focuslock.app",
            longVersionCode = 1020L,
            versionName = "2.0",
            signingCertSha256Hex = setOf(otherCert)
        )
        val res = SelfUpdateVerifyMath.verifySelfUpdate(candidate, installed, isSelfUpdateLockArmed = false)
        assertFalse(res.allowed)
        assertEquals(SelfUpdateRejectReason.SIGNING_CERT_MISMATCH, res.rejectReason)
    }

    @Test
    fun reject_whenSelfUpdateLockIsArmed() {
        val candidate = SelfUpdateCandidateInfo(
            packageName = "com.focuslock.app",
            longVersionCode = 1020L,
            versionName = "2.0",
            signingCertSha256Hex = setOf(validCert)
        )
        val res = SelfUpdateVerifyMath.verifySelfUpdate(candidate, installed, isSelfUpdateLockArmed = true)
        assertFalse(res.allowed)
        assertEquals(SelfUpdateRejectReason.SELF_UPDATE_LOCKED, res.rejectReason)
    }

    @Test
    fun reject_whenVersionCodeIsLower() {
        val candidate = SelfUpdateCandidateInfo(
            packageName = "com.focuslock.app",
            longVersionCode = 1009L,
            versionName = "2.0",
            signingCertSha256Hex = setOf(validCert)
        )
        val res = SelfUpdateVerifyMath.verifySelfUpdate(candidate, installed, isSelfUpdateLockArmed = false)
        assertFalse(res.allowed)
        assertEquals(SelfUpdateRejectReason.DOWNGRADE_VERSION_CODE, res.rejectReason)
        assertEquals(SelfUpdateVerifyMath.DOWNGRADE_BLOCKED_MESSAGE, res.message)
    }

    @Test
    fun reject_whenVersionCodeEqualAndVersionNameLower() {
        val candidate = SelfUpdateCandidateInfo(
            packageName = "com.focuslock.app",
            longVersionCode = 1010L,
            versionName = "1.4",
            signingCertSha256Hex = setOf(validCert)
        )
        val res = SelfUpdateVerifyMath.verifySelfUpdate(candidate, installed, isSelfUpdateLockArmed = false)
        assertFalse(res.allowed)
        assertEquals(SelfUpdateRejectReason.DOWNGRADE_VERSION_NAME, res.rejectReason)
        assertEquals(SelfUpdateVerifyMath.DOWNGRADE_BLOCKED_MESSAGE, res.message)
    }

    @Test
    fun allow_whenValidUpgrade() {
        val higherCode = SelfUpdateCandidateInfo(
            packageName = "com.focuslock.app",
            longVersionCode = 1011L,
            versionName = "1.5",
            signingCertSha256Hex = setOf(validCert.uppercase())
        )
        val resHigherCode = SelfUpdateVerifyMath.verifySelfUpdate(higherCode, installed, isSelfUpdateLockArmed = false)
        assertTrue(resHigherCode.allowed)
        assertNull(resHigherCode.rejectReason)

        val higherNameSameCode = SelfUpdateCandidateInfo(
            packageName = "com.focuslock.app",
            longVersionCode = 1010L,
            versionName = "1.6",
            signingCertSha256Hex = setOf(validCert)
        )
        val resHigherName = SelfUpdateVerifyMath.verifySelfUpdate(higherNameSameCode, installed, isSelfUpdateLockArmed = false)
        assertTrue(resHigherName.allowed)
        assertNull(resHigherName.rejectReason)
    }

    @Test
    fun chromeDownloadPolicy_neverBlocksApkWhenInstallAndSideloadOff() {
        val unlockedAll = SelfUpdateVerifyMath.computeChromeDownloadPolicy(
            globalInstallLockArmed = false,
            unknownSourcesLockArmed = false,
            selfUpdateLockArmed = false
        )
        assertEquals(SelfUpdateVerifyMath.CHROME_DOWNLOAD_RESTRICTIONS_NONE, unlockedAll.downloadRestrictions)
        assertNotNull(unlockedAll.exemptDomainFileTypePairsJson)

        val installOffSelfUpdateOn = SelfUpdateVerifyMath.computeChromeDownloadPolicy(
            globalInstallLockArmed = false,
            unknownSourcesLockArmed = false,
            selfUpdateLockArmed = true
        )
        assertEquals(SelfUpdateVerifyMath.CHROME_DOWNLOAD_RESTRICTIONS_NONE, installOffSelfUpdateOn.downloadRestrictions)
        assertNull(installOffSelfUpdateOn.exemptDomainFileTypePairsJson)
    }

    @Test
    fun chromeDownloadPolicy_allowsGithubArtifactsWhenSelfUpdateOffEvenWhileInstallLocked() {
        val installOnSelfUpdateOff = SelfUpdateVerifyMath.computeChromeDownloadPolicy(
            globalInstallLockArmed = true,
            unknownSourcesLockArmed = false,
            selfUpdateLockArmed = false
        )
        assertEquals(
            SelfUpdateVerifyMath.CHROME_DOWNLOAD_RESTRICTIONS_MALICIOUS_ONLY,
            installOnSelfUpdateOff.downloadRestrictions
        )
        val json = installOnSelfUpdateOff.exemptDomainFileTypePairsJson.orEmpty()
        assertTrue(json.contains("github.com"))
        assertTrue(json.contains("githubusercontent.com"))
        assertTrue(json.contains("\"apk\""))
        assertTrue(json.contains("\"zip\""))
    }

    @Test
    fun chromeDownloadPolicy_blocksDangerousFileTypesOnlyWhenInstallAndSelfUpdateBothArmed() {
        val bothArmed = SelfUpdateVerifyMath.computeChromeDownloadPolicy(
            globalInstallLockArmed = true,
            unknownSourcesLockArmed = true,
            selfUpdateLockArmed = true
        )
        assertEquals(SelfUpdateVerifyMath.CHROME_DOWNLOAD_RESTRICTIONS_DANGEROUS, bothArmed.downloadRestrictions)
        assertNull(bothArmed.exemptDomainFileTypePairsJson)
    }
}
