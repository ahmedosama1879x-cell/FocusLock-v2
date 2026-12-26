package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStoreLockMathTest {

    @Test
    fun knownAppStores_containsAllRequiredStores() {
        val expected = setOf(
            "com.android.vending",
            "com.sec.android.app.samsungapps",
            "com.uptodown",
            "com.apkpure.aegon",
            "org.fdroid.fdroid",
            "com.aurora.store",
            "cm.aptoide.pt",
            "com.taptap",
            "com.taptap.global",
            "dev.imranr.obtainium",
            "com.amazon.venezia",
            "com.huawei.appmarket",
            "com.qooapp.qoohelper",
            "com.xiaomi.mipicks",
            "com.heytap.market",
            "com.aptoide.partners"
        )
        assertEquals(expected, AppStoreLockMath.KNOWN_APP_STORE_PACKAGES)
        expected.forEach { pkg ->
            assertTrue("Expected known store: $pkg", AppStoreLockMath.isKnownAppStore(pkg))
        }
    }

    @Test
    fun classifyTargets_includesKnownStoresEvenWhenSystemApps() {
        val candidates = listOf(
            InstalledAppStoreCandidate("com.android.vending", isSystemApp = true, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.sec.android.app.samsungapps", isSystemApp = true, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.uptodown", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("org.fdroid.fdroid", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.xiaomi.mipicks", isSystemApp = true, requestsInstallPackages = false),
            InstalledAppStoreCandidate("com.heytap.market", isSystemApp = false, requestsInstallPackages = false),
            InstalledAppStoreCandidate("com.aptoide.partners", isSystemApp = false, requestsInstallPackages = false)
        )
        val result = AppStoreLockMath.classifyAppStoreTargets(candidates)
        assertEquals(
            listOf(
                "com.android.vending",
                "com.aptoide.partners",
                "com.heytap.market",
                "com.sec.android.app.samsungapps",
                "com.uptodown",
                "com.xiaomi.mipicks",
                "org.fdroid.fdroid"
            ),
            result.knownStorePackages
        )
        assertTrue(result.dynamicStorePackages.isEmpty())
        assertEquals(result.knownStorePackages, result.allTargetPackages)
    }

    @Test
    fun classifyTargets_neverMatchesWhatsappDriveGmailOrDynamicInstallers() {
        val candidates = listOf(
            InstalledAppStoreCandidate("com.whatsapp", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.google.android.apps.docs", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.google.android.gm", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("org.telegram.messenger", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.example.rogue.store", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.focuslock.app", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.android.chrome", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.sec.android.app.myfiles", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.android.vending", isSystemApp = true, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.uptodown", isSystemApp = false, requestsInstallPackages = true)
        )
        val result = AppStoreLockMath.classifyAppStoreTargets(candidates)
        assertEquals(listOf("com.android.vending", "com.uptodown"), result.knownStorePackages)
        assertTrue(result.dynamicStorePackages.isEmpty())
        assertEquals(listOf("com.android.vending", "com.uptodown"), result.allTargetPackages)
        assertFalse(result.allTargetPackages.contains("com.whatsapp"))
        assertFalse(result.allTargetPackages.contains("com.google.android.apps.docs"))
        assertFalse(result.allTargetPackages.contains("com.google.android.gm"))
        assertFalse(result.allTargetPackages.contains("org.telegram.messenger"))
        assertFalse(result.allTargetPackages.contains("com.example.rogue.store"))
        assertFalse(result.allTargetPackages.contains("com.focuslock.app"))
    }

    @Test
    fun playStoreUsesDirectHideAndSafeReleasePreservesOwnership() {
        assertTrue(AppStoreLockMath.shouldUseHideDirectly("com.android.vending"))
        assertFalse(AppStoreLockMath.shouldUseHideDirectly("com.uptodown"))
        assertFalse(AppStoreLockMath.shouldUseHideDirectly("com.sec.android.app.samsungapps"))

        val safeUnsuspend = AppStoreLockMath.computeSafeUnsuspendTargets(
            appStoreHeldPackages = setOf("com.sec.android.app.samsungapps", "com.uptodown", "org.fdroid.fdroid"),
            userSuspendedPackages = setOf("com.uptodown"),
            browserLockHeldPackages = setOf("org.fdroid.fdroid")
        )
        assertEquals(listOf("com.sec.android.app.samsungapps"), safeUnsuspend)

        val safeUnhide = AppStoreLockMath.computeSafeUnhideTargets(
            appStoreHiddenPackages = setOf("com.android.vending", "com.uptodown"),
            userHiddenPackages = setOf("com.uptodown")
        )
        assertEquals(listOf("com.android.vending"), safeUnhide)
    }
}
