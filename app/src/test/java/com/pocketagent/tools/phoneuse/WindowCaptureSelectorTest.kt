package com.pocketagent.tools.phoneuse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowCaptureSelectorTest {

    private val selfPkg = "com.pocketagent"

    @Test
    fun selectsThirdPartyAppAndExcludesFloatingOverlay() {
        val app = ScreenWindowCandidate(
            windowId = 10,
            isApplicationWindow = true,
            packageName = "com.ss.android.ugc.lifeservices",
            isActive = true,
            isFocused = true,
            layer = 1,
            bounds = UiBounds(0, 0, 1440, 3096)
        )
        val overlay = ScreenWindowCandidate(
            windowId = 20,
            isApplicationWindow = false, // TYPE_APPLICATION_OVERLAY maps to TYPE_SYSTEM
            packageName = selfPkg,
            isActive = false,
            isFocused = false,
            layer = 9,
            bounds = UiBounds(100, 400, 1200, 1400)
        )

        val result = WindowCaptureSelector.selectTargets(listOf(app, overlay), selfPkg)
        assertEquals(listOf(app), result)
    }

    @Test
    fun selectsThirdPartyAppEvenWhenFloatingOverlayIsActive() {
        val app = ScreenWindowCandidate(
            windowId = 10,
            isApplicationWindow = true,
            packageName = "com.example.shop",
            isActive = false,
            isFocused = false,
            layer = 2,
            bounds = UiBounds(0, 0, 1080, 2400)
        )
        val overlay = ScreenWindowCandidate(
            windowId = 21,
            isApplicationWindow = false,
            packageName = selfPkg,
            isActive = true,
            isFocused = true,
            layer = 10,
            bounds = UiBounds(50, 300, 900, 1200)
        )

        val result = WindowCaptureSelector.selectTargets(listOf(app, overlay), selfPkg)
        assertEquals(listOf(app), result)
    }

    @Test
    fun compositesBaseActivityAndSmallerInAppDialogBottomToTop() {
        val activity = ScreenWindowCandidate(
            windowId = 10,
            isApplicationWindow = true,
            packageName = "com.example.shop",
            isActive = false,
            isFocused = false,
            layer = 10,
            bounds = UiBounds(0, 0, 1440, 3096)
        )
        val dialog = ScreenWindowCandidate(
            windowId = 11,
            isApplicationWindow = true,
            packageName = "com.example.shop",
            isActive = true,
            isFocused = true,
            layer = 12,
            bounds = UiBounds(120, 900, 1320, 2100)
        )
        val overlay = ScreenWindowCandidate(
            windowId = 30,
            isApplicationWindow = false,
            packageName = selfPkg,
            isActive = false,
            isFocused = false,
            layer = 20,
            bounds = UiBounds(0, 200, 1000, 1000)
        )

        val result = WindowCaptureSelector.selectTargets(listOf(dialog, overlay, activity), selfPkg)
        assertEquals(listOf(activity, dialog), result)
    }

    @Test
    fun compositesBaseActivityAndFullscreenBottomSheetDialogBottomToTop() {
        val activity = ScreenWindowCandidate(
            windowId = 10,
            isApplicationWindow = true,
            packageName = "com.example.shop",
            isActive = false,
            isFocused = false,
            layer = 10,
            bounds = UiBounds(0, 0, 1440, 3096)
        )
        val sheet = ScreenWindowCandidate(
            windowId = 12,
            isApplicationWindow = true,
            packageName = "com.example.shop",
            isActive = true,
            isFocused = true,
            layer = 12,
            bounds = UiBounds(0, 0, 1440, 3096)
        )

        val result = WindowCaptureSelector.selectTargets(listOf(activity, sheet), selfPkg)
        assertEquals(listOf(activity, sheet), result)
    }

    @Test
    fun splitScreenSelectsActiveAppOrPreferredPackage() {
        val topApp = ScreenWindowCandidate(
            windowId = 1,
            isApplicationWindow = true,
            packageName = "com.example.a",
            isActive = false,
            isFocused = false,
            layer = 5,
            bounds = UiBounds(0, 0, 1080, 1200)
        )
        val bottomApp = ScreenWindowCandidate(
            windowId = 2,
            isApplicationWindow = true,
            packageName = "com.example.b",
            isActive = true,
            isFocused = true,
            layer = 6,
            bounds = UiBounds(0, 1220, 1080, 2400)
        )

        assertEquals(
            listOf(bottomApp),
            WindowCaptureSelector.selectTargets(listOf(topApp, bottomApp), selfPkg)
        )
        assertEquals(
            listOf(topApp),
            WindowCaptureSelector.selectTargets(
                listOf(topApp, bottomApp),
                selfPkg,
                preferredPackage = "com.example.a"
            )
        )
    }

    @Test
    fun keepsOpaqueCanvasOrGameWindowWithNullPackageName() {
        val game = ScreenWindowCandidate(
            windowId = 77,
            isApplicationWindow = true,
            packageName = null,
            isActive = true,
            isFocused = true,
            layer = 3,
            bounds = UiBounds(0, 0, 1080, 2400)
        )
        val overlay = ScreenWindowCandidate(
            windowId = 88,
            isApplicationWindow = false,
            packageName = selfPkg,
            isActive = false,
            isFocused = false,
            layer = 10,
            bounds = UiBounds(100, 100, 600, 600)
        )

        val result = WindowCaptureSelector.selectTargets(listOf(game, overlay), selfPkg)
        assertEquals(listOf(game), result)
    }

    @Test
    fun selectsSelfApplicationWindowWhenPocketAgentIsOnlyForegroundApp() {
        val selfActivity = ScreenWindowCandidate(
            windowId = 5,
            isApplicationWindow = true,
            packageName = selfPkg,
            isActive = true,
            isFocused = true,
            layer = 4,
            bounds = UiBounds(0, 0, 1440, 3096)
        )
        val overlay = ScreenWindowCandidate(
            windowId = 6,
            isApplicationWindow = false,
            packageName = selfPkg,
            isActive = false,
            isFocused = false,
            layer = 12,
            bounds = UiBounds(200, 500, 1200, 1300)
        )

        val result = WindowCaptureSelector.selectTargets(listOf(selfActivity, overlay), selfPkg)
        assertEquals(listOf(selfActivity), result)
    }

    @Test
    fun returnsEmptyForInvalidBoundsOrSystemOnlyWindows() {
        val emptyBounds = ScreenWindowCandidate(
            windowId = 1,
            isApplicationWindow = true,
            packageName = "com.example.a",
            isActive = true,
            isFocused = true,
            layer = 1,
            bounds = UiBounds(0, 0, 0, 0)
        )
        val invalidId = ScreenWindowCandidate(
            windowId = -1,
            isApplicationWindow = true,
            packageName = "com.example.a",
            isActive = true,
            isFocused = true,
            layer = 1,
            bounds = UiBounds(0, 0, 100, 100)
        )
        val systemBar = ScreenWindowCandidate(
            windowId = 2,
            isApplicationWindow = false,
            packageName = "com.android.systemui",
            isActive = false,
            isFocused = false,
            layer = 20,
            bounds = UiBounds(0, 0, 1440, 120)
        )

        assertTrue(WindowCaptureSelector.selectTargets(listOf(emptyBounds, invalidId, systemBar), selfPkg).isEmpty())
    }
}
