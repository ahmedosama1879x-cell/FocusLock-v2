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
            "com.qooapp.qoohelper"
        )
        assertTrue(AppStoreLockMath.KNOWN_APP_STORE_PACKAGES.containsAll(expected))
        expected.forEach { pkg ->
            assertTrue("Expected known store: $pkg", AppStoreLockMath.isKnownAppStore(pkg))
        }
    }

    @Test
    fun classifyTargets_includesKnownStoresEvenWhenSystemApps() {
        val candidates = listOf(
            InstalledAppStoreCandidate("com.android.vending", isSystemApp = true, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.sec.android.app.samsungapps", isSystemApp = true, requestsInstallPackages = true),
            InstalledAppStoreCandidate("org.fdroid.fdroid", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("dev.imranr.obtainium", isSystemApp = false, requestsInstallPackages = true)
        )
        val result = AppStoreLockMath.classifyAppStoreTargets(candidates)
        assertEquals(
            listOf(
                "com.android.vending",
                "com.sec.android.app.samsungapps",
                "dev.imranr.obtainium",
                "org.fdroid.fdroid"
            ),
            result.knownStorePackages
        )
        assertTrue(result.dynamicStorePackages.isEmpty())
        assertEquals(result.knownStorePackages, result.allTargetPackages)
    }

    @Test
    fun classifyTargets_detectsDynamicNonSystemInstallers() {
        val candidates = listOf(
            InstalledAppStoreCandidate("com.example.rogue.store", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.example.normal.app", isSystemApp = false, requestsInstallPackages = false),
            InstalledAppStoreCandidate("com.oem.system.updater", isSystemApp = true, requestsInstallPackages = true)
        )
        val result = AppStoreLockMath.classifyAppStoreTargets(candidates)
        assertTrue(result.knownStorePackages.isEmpty())
        assertEquals(listOf("com.example.rogue.store"), result.dynamicStorePackages)
        assertEquals(listOf("com.example.rogue.store"), result.allTargetPackages)
    }

    @Test
    fun classifyTargets_excludesFocusLockBrowsersAndFileManagers() {
        val candidates = listOf(
            InstalledAppStoreCandidate("com.focuslock.app", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.android.chrome", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("org.mozilla.firefox", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.custom.browser", isSystemApp = false, requestsInstallPackages = true, isBrowser = true),
            InstalledAppStoreCandidate("com.extra.browser", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.sec.android.app.myfiles", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.google.android.apps.nbu.files", isSystemApp = false, requestsInstallPackages = true),
            InstalledAppStoreCandidate("com.custom.filemgr", isSystemApp = false, requestsInstallPackages = true, isFileManager = true),
            InstalledAppStoreCandidate("com.thirdparty.altstore", isSystemApp = false, requestsInstallPackages = true)
        )
        val result = AppStoreLockMath.classifyAppStoreTargets(
            candidates = candidates,
            extraBrowserPackages = setOf("com.extra.browser")
        )
        assertEquals(listOf("com.thirdparty.altstore"), result.dynamicStorePackages)
        assertFalse(result.allTargetPackages.contains("com.focuslock.app"))
        assertFalse(result.allTargetPackages.contains("com.android.chrome"))
        assertFalse(result.allTargetPackages.contains("com.sec.android.app.myfiles"))
    }

    @Test
    fun computeSafeUnsuspendTargets_preservesUserAndBrowserOwnership() {
        val safe = AppStoreLockMath.computeSafeUnsuspendTargets(
            appStoreHeldPackages = setOf("com.android.vending", "com.uptodown", "org.fdroid.fdroid"),
            userSuspendedPackages = setOf("com.uptodown"),
            browserLockHeldPackages = setOf("org.fdroid.fdroid")
        )
        assertEquals(listOf("com.android.vending"), safe)
    }
}
