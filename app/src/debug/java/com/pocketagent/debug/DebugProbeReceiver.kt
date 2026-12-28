package com.pocketagent.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.os.Process
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import com.pocketagent.PocketAgentApp
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import com.pocketagent.tools.phoneuse.ScreenWindowCandidate
import com.pocketagent.tools.phoneuse.UiBounds
import com.pocketagent.tools.phoneuse.UiTreeCompressor
import com.pocketagent.tools.phoneuse.WindowCaptureSelector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Debug-only read-only probe receiver invocable solely via `adb shell` (DUMP permission).
 * Completely excluded from Release builds (`app/src/debug/`).
 */
class DebugProbeReceiver : BroadcastReceiver() {

    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DEBUG_PROBE) return
        val cmd = intent.getStringExtra("cmd")?.trim()?.lowercase()?.ifEmpty { "status" } ?: "status"
        val preferredPkg = intent.getStringExtra("pkg")?.trim()?.takeIf { it.isNotEmpty() }
        val appContext = context.applicationContext
        val pending = goAsync()

        probeScope.launch {
            var ok = false
            var resultObj: JsonObject? = null
            var errorMsg: String? = null
            try {
                val app = appContext as? PocketAgentApp
                    ?: error("Application is not PocketAgentApp")
                val outDir = File(appContext.cacheDir, "debug_probe").apply { mkdirs() }
                when (cmd) {
                    "status" -> {
                        resultObj = runStatus(app)
                        ok = true
                    }
                    "dump_windows" -> {
                        resultObj = runDumpWindows(appContext, preferredPkg)
                        ok = true
                    }
                    "capture_window" -> {
                        resultObj = runCaptureWindow(app, outDir, preferredPkg, runOcr = false)
                        ok = true
                    }
                    "ocr_window" -> {
                        resultObj = runCaptureWindow(app, outDir, preferredPkg, runOcr = true)
                        ok = true
                    }
                    else -> {
                        errorMsg = "Unsupported probe cmd: $cmd (expected status|dump_windows|capture_window|ocr_window)"
                    }
                }
            } catch (t: Throwable) {
                ok = false
                errorMsg = t.message ?: t::class.java.simpleName
            } finally {
                val payload = buildJsonObject {
                    put("cmd", cmd)
                    put("timestampMs", System.currentTimeMillis())
                    put("ok", ok)
                    put("pid", Process.myPid())
                    if (resultObj != null) put("result", resultObj)
                    if (errorMsg != null) put("error", errorMsg)
                }.toString()
                writeAtomic(File(appContext.cacheDir, "debug_probe/last_probe.json"), payload)
                Log.i(TAG, "probe cmd=$cmd ok=$ok")
                pending.finish()
            }
        }
    }

    private suspend fun runStatus(app: PocketAgentApp): JsonObject {
        val active = app.container.modelRouter.getActiveProfile()
        val caps = active?.let { app.container.modelRouter.resolveCapabilities(it) }
        val service = AgentAccessibilityService.currentInstance
        val shizukuSnap = app.container.shizukuManager.state.value
        val shizukuActive = app.container.shizukuManager.isActiveAndReady()
        return buildJsonObject {
            put("pid", Process.myPid())
            put("sdkInt", Build.VERSION.SDK_INT)
            put("release", Build.VERSION.RELEASE)
            put("accessibilityConnected", AgentAccessibilityService.isRunning())
            put("activePackage", service?.getCurrentPackage().orEmpty())
            put("canDrawOverlays", app.container.floatingOverlayManager.canDrawOverlays())
            put("shizukuEnabled", shizukuSnap.enabled)
            put("shizukuStatus", shizukuSnap.status.name)
            put("shizukuActive", shizukuActive)
            if (shizukuSnap.uid != null) put("shizukuUid", shizukuSnap.uid)
            if (active != null && caps != null) {
                put("activeProfile", buildJsonObject {
                    put("id", active.id)
                    put("name", active.name)
                    put("type", active.type.name)
                    put("modelId", active.modelId)
                    put("supportsVision", caps.supportsVision)
                    put("supportsImageGeneration", caps.supportsImageGeneration)
                    put("supportsReasoning", caps.supportsReasoning)
                    put("supportsToolCalling", caps.supportsToolCalling)
                    put("maxContextTokens", caps.maxContextTokens)
                    put("fromRemoteMetadata", caps.fromRemoteMetadata)
                })
            }
        }
    }

    private fun runDumpWindows(context: Context, preferredPkg: String?): JsonObject {
        val service = AgentAccessibilityService.currentInstance
            ?: error("AgentAccessibilityService is not connected")
        val allWindows = runCatching { service.windows }.getOrNull().orEmpty()
        val defaultCandidates = mutableListOf<ScreenWindowCandidate>()
        val windowsJson = buildJsonArray {
            for (win in allWindows) {
                val rect = Rect()
                win.getBoundsInScreen(rect)
                val pkg = runCatching {
                    win.root?.packageName?.toString()?.takeIf { it.isNotBlank() }
                }.getOrNull()
                val bounds = UiBounds(rect.left, rect.top, rect.right, rect.bottom)
                val dispId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    win.displayId
                } else {
                    Display.DEFAULT_DISPLAY
                }
                if (dispId == Display.DEFAULT_DISPLAY) {
                    defaultCandidates += ScreenWindowCandidate(
                        windowId = win.id,
                        isApplicationWindow = win.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                        packageName = pkg,
                        isActive = win.isActive,
                        isFocused = win.isFocused,
                        layer = win.layer,
                        bounds = bounds
                    )
                }
                add(buildJsonObject {
                    put("windowId", win.id)
                    put("displayId", dispId)
                    put("type", win.type)
                    put("typeName", windowTypeName(win.type))
                    put("packageName", pkg ?: "")
                    put("isActive", win.isActive)
                    put("isFocused", win.isFocused)
                    put("layer", win.layer)
                    put("bounds", "${rect.left},${rect.top},${rect.right},${rect.bottom}")
                })
            }
        }
        val selected = WindowCaptureSelector.selectTargets(
            windows = defaultCandidates,
            selfPackageName = context.packageName,
            preferredPackage = preferredPkg
        )
        val snapshot = service.captureScreenSnapshot()
        val treePreview = UiTreeCompressor.formatForLlm(snapshot, includeBounds = true).take(1_500)
        return buildJsonObject {
            put("windowCount", allWindows.size)
            put("windows", windowsJson)
            put("selectedWindowIds", buildJsonArray {
                selected.forEach { add(JsonPrimitive(it.windowId)) }
            })
            put("snapshotPackage", snapshot.packageName)
            put("nodeCount", snapshot.nodes.size)
            put("hasPasswordField", snapshot.hasPasswordField)
            put("treePreview", treePreview)
        }
    }

    private suspend fun runCaptureWindow(
        app: PocketAgentApp,
        outDir: File,
        preferredPkg: String?,
        runOcr: Boolean
    ): JsonObject {
        val service = AgentAccessibilityService.currentInstance
            ?: error("AgentAccessibilityService is not connected")
        val startedAt = System.currentTimeMillis()
        val b64 = service.takeScreenshotBase64Jpeg(preferredPackage = preferredPkg)
            .getOrElse { throw it }
        val captureDurationMs = System.currentTimeMillis() - startedAt
        val jpegBytes = Base64.decode(b64, Base64.DEFAULT)
        val captureFile = File(outDir, "last_capture.jpg")
        captureFile.writeBytes(jpegBytes)

        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)

        var ocrDurationMs: Long? = null
        var ocrText: String? = null
        if (runOcr) {
            val ocrStart = System.currentTimeMillis()
            ocrText = app.container.offlineOcrEngine.recognizeJpegBase64(b64)
                .getOrElse { throw it }
                .take(4_000)
            ocrDurationMs = System.currentTimeMillis() - ocrStart
        }

        return buildJsonObject {
            put("activePackage", service.getCurrentPackage())
            put("capturePath", captureFile.absolutePath)
            put("width", opts.outWidth)
            put("height", opts.outHeight)
            put("jpegBytes", jpegBytes.size)
            put("durationMs", captureDurationMs)
            if (ocrDurationMs != null) put("ocrDurationMs", ocrDurationMs)
            if (ocrText != null) put("ocrText", ocrText)
        }
    }

    private fun windowTypeName(type: Int): String = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "TYPE_APPLICATION"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "TYPE_SYSTEM"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "TYPE_INPUT_METHOD"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "TYPE_ACCESSIBILITY_OVERLAY"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "TYPE_SPLIT_SCREEN_DIVIDER"
        AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> "TYPE_MAGNIFICATION_OVERLAY"
        else -> "TYPE_$type"
    }

    private fun writeAtomic(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (target.exists() && !tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        } else if (!target.exists() && !tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val ACTION_DEBUG_PROBE = "com.pocketagent.DEBUG_PROBE"
        private const val TAG = "PocketAgentDebug"
    }
}
