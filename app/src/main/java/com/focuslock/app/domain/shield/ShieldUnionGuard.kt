package com.focuslock.app.domain.shield

/** Pure-JVM union-of-locks guard: M20 must never clear a restriction another armed lock owns. */
object ShieldUnionGuard {
    const val DNS = "no_config_private_dns"
    const val INSTALL_APPS = "no_install_apps"
    const val UNKNOWN_SOURCES = "no_install_unknown_sources"

    fun canClear(restriction: String, dnsLock: Boolean, installLock: Boolean, unknownSourcesLock: Boolean): Boolean =
        when (restriction) {
            DNS -> !dnsLock
            INSTALL_APPS -> !installLock
            UNKNOWN_SOURCES -> !installLock && !unknownSourcesLock
            else -> true
        }

    /** DISALLOW_APPS_CONTROL may be cleared only when no armed `apps_control_lock` owns it. */
    fun canClearAppsControl(appsControlLock: Boolean): Boolean = !appsControlLock
}
