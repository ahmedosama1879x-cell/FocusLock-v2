package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppGroupMathTest {

    @Test
    fun codecRoundTripPreservesGroupsAndSanitizesPackages() {
        val input = listOf(
            AppGroup(
                id = "g_social",
                name = "Social Media",
                packages = setOf("com.instagram.android", "com.zhiliaoapp.musically", "com.android.vending")
            ),
            AppGroup(
                id = "g_games",
                name = "Games 100%",
                packages = setOf("com.supercell.clashroyale", "com.google.android.gms", "com.focuslock.app")
            ),
            AppGroup(
                id = "g_empty",
                name = "Study",
                packages = emptySet()
            )
        )

        val encoded = AppGroupMath.encode(input, selfPackage = "com.focuslock.app")
        val decoded = AppGroupMath.decode(encoded, selfPackage = "com.focuslock.app")

        assertEquals(3, decoded.size)
        assertEquals("g_social", decoded[0].id)
        assertEquals("Social Media", decoded[0].name)
        assertEquals(setOf("com.instagram.android", "com.zhiliaoapp.musically"), decoded[0].packages)

        assertEquals("g_games", decoded[1].id)
        assertEquals("Games 100%", decoded[1].name)
        assertEquals(setOf("com.supercell.clashroyale"), decoded[1].packages)

        assertEquals("g_empty", decoded[2].id)
        assertEquals("Study", decoded[2].name)
        assertTrue(decoded[2].packages.isEmpty())
    }

    @Test
    fun decodeResilientToCorruptLinesAndDuplicates() {
        val raw = listOf(
            "",
            "corrupt_garbage_line",
            "ag9|bad_version|Social|com.example.a",
            "ag1|missing_columns|Social",
            "ag1||BlankId|com.example.a",
            "ag1|g_blank_name|   |com.example.a",
            "ag1|g_ok|Social|com.example.b,com.android.vending,com.example.a,com.google.android.gms",
            "ag1|g_ok|DuplicateShouldBeSkipped|com.example.c",
            "ag1|g_study|Study|"
        ).joinToString("\n")

        val decoded = AppGroupMath.decode(raw, selfPackage = "com.focuslock.app")

        assertEquals(2, decoded.size)
        assertEquals("g_ok", decoded[0].id)
        assertEquals("Social", decoded[0].name)
        assertEquals(setOf("com.example.a", "com.example.b"), decoded[0].packages)
        assertEquals("g_study", decoded[1].id)
        assertEquals("Study", decoded[1].name)
        assertTrue(decoded[1].packages.isEmpty())
    }

    @Test
    fun sanitizePackagesStripsProtectedAndMalformedEntries() {
        val sanitized = AppGroupMath.sanitizePackages(
            packages = listOf(
                "  com.reddit.frontpage  ",
                "com.android.vending",
                "com.google.android.gms",
                "com.focuslock.app",
                "com.custom.self",
                "",
                "   ",
                "bad|pipe.pkg",
                "bad,comma.pkg",
                "bad space.pkg",
                "com.discord",
                "com.discord"
            ),
            selfPackage = "com.custom.self"
        )

        assertEquals(setOf("com.discord", "com.reddit.frontpage"), sanitized)
        assertFalse("com.android.vending" in sanitized)
        assertFalse("com.google.android.gms" in sanitized)
        assertFalse("com.focuslock.app" in sanitized)
        assertFalse("com.custom.self" in sanitized)
    }

    @Test
    fun parseCustomTimeHandlesExactMinutesClampingAndFallbacks() {
        val fallback = 22 * 60 + 30 // 22:30 = 1350

        // Exact 1-minute precision: 21:54 -> 1314
        assertEquals(1314, AppGroupMath.parseCustomTime("21", "54", fallback))
        assertEquals(0, AppGroupMath.parseCustomTime("00", "00", fallback))
        assertEquals(545, AppGroupMath.parseCustomTime("09", "05", fallback))

        // Out-of-range clamping: "25" -> 23, "75" -> 59
        assertEquals(23 * 60 + 59, AppGroupMath.parseCustomTime("25", "75", fallback))
        assertEquals(23 * 60 + 10, AppGroupMath.parseCustomTime("99", "10", fallback))
        assertEquals(10 * 60 + 59, AppGroupMath.parseCustomTime("10", "60", fallback))

        // Blank and non-digit fallback per component
        assertEquals(fallback, AppGroupMath.parseCustomTime("", "", fallback))
        assertEquals(fallback, AppGroupMath.parseCustomTime("ab", "cd", fallback))
        assertEquals(22 * 60 + 15, AppGroupMath.parseCustomTime("", "15", fallback))
        assertEquals(7 * 60 + 30, AppGroupMath.parseCustomTime("07", "", fallback))

        // Formatting helpers
        assertEquals("21", AppGroupMath.formatHour(1314))
        assertEquals("54", AppGroupMath.formatMinute(1314))
        assertEquals("00", AppGroupMath.formatHour(-10))
        assertEquals("59", AppGroupMath.formatMinute(9999))
    }
}
