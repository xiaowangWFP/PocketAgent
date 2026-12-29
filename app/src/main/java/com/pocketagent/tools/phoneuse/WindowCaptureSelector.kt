package com.pocketagent.tools.phoneuse

data class ScreenWindowCandidate(
    val windowId: Int,
    val isApplicationWindow: Boolean,
    val packageName: String?,
    val isActive: Boolean,
    val isFocused: Boolean,
    val layer: Int,
    val bounds: UiBounds
) {
    val area: Long get() = bounds.width.toLong() * bounds.height.toLong()
}

/**
 * Selects target application windows for API 34+ `takeScreenshotOfWindow()`.
 * Excludes non-application windows (overlays such as `TYPE_APPLICATION_OVERLAY`, which AOSP maps
 * to `AccessibilityWindowInfo.TYPE_SYSTEM`, as well as status bar, nav bar, and IME).
 */
object WindowCaptureSelector {

    fun selectTargets(
        windows: List<ScreenWindowCandidate>,
        selfPackageName: String,
        preferredPackage: String? = null
    ): List<ScreenWindowCandidate> {
        val validAppWindows = windows.filter {
            it.isApplicationWindow && it.windowId >= 0 && !it.bounds.isEmpty
        }
        if (validAppWindows.isEmpty()) return emptyList()

        val nonSelf = validAppWindows.filter { it.packageName != selfPackageName }
        val self = validAppWindows.filter { it.packageName == selfPackageName }
        val preferred = preferredPackage?.trim()
            ?.takeIf { it.isNotEmpty() && it != "unknown" && it != selfPackageName }

        val targetPool: List<ScreenWindowCandidate> = when {
            preferred != null && nonSelf.any { it.packageName == preferred } -> {
                nonSelf.filter { it.packageName == preferred }
            }
            nonSelf.isNotEmpty() -> {
                val primary = nonSelf.maxWith(
                    compareBy<ScreenWindowCandidate> { it.isActive || it.isFocused }
                        .thenBy { it.layer }
                        .thenBy { it.area }
                )
                if (primary.packageName != null) {
                    nonSelf.filter { it.packageName == primary.packageName }
                } else {
                    return listOf(primary)
                }
            }
            self.isNotEmpty() -> self
            else -> return emptyList()
        }

        val topWin = targetPool.maxWith(
            compareBy<ScreenWindowCandidate> { it.layer }
                .thenBy { it.isActive || it.isFocused }
                .thenBy { it.area }
        )
        val baseWin = targetPool
            .filter { it.windowId != topWin.windowId && it.layer < topWin.layer }
            .maxWithOrNull(
                compareBy<ScreenWindowCandidate> { it.area }
                    .thenBy { it.layer }
            )

        return if (baseWin != null) listOf(baseWin, topWin) else listOf(topWin)
    }
}
