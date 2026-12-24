package com.pocketagent.tools.phoneuse

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

class AppLauncherHelper(private val context: Context) {

    private val aliasMap = mapOf(
        "设置" to listOf("com.android.settings"),
        "settings" to listOf("com.android.settings"),
        "chrome" to listOf("com.android.chrome"),
        "谷歌浏览器" to listOf("com.android.chrome"),
        "浏览器" to listOf("com.android.browser", "com.android.chrome"),
        "b站" to listOf("tv.danmaku.bili"),
        "bilibili" to listOf("tv.danmaku.bili"),
        "哔哩哔哩" to listOf("tv.danmaku.bili"),
        "微信" to listOf("com.tencent.mm"),
        "wechat" to listOf("com.tencent.mm"),
        "qq" to listOf("com.tencent.mobileqq"),
        "日历" to listOf("com.android.calendar", "com.google.android.calendar"),
        "时钟" to listOf("com.android.deskclock"),
        "闹钟" to listOf("com.android.deskclock"),
        "计算器" to listOf("com.miui.calculator", "com.android.calculator2"),
        "相册" to listOf("com.miui.gallery", "com.google.android.apps.photos"),
        "文件管理" to listOf("com.android.fileexplorer", "com.google.android.apps.nbu.files")
    )

    fun launchApp(query: String): Result<String> {
        val raw = query.trim()
        if (raw.isEmpty()) {
            return Result.failure(IllegalArgumentException("应用名称或包名不能为空"))
        }
        val pm = context.packageManager

        // 1. Direct package name match
        pm.getLaunchIntentForPackage(raw)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return Result.success("已启动应用：$raw")
        }

        // 2. Built-in alias lookup
        aliasMap[raw.lowercase()]?.forEach { pkg ->
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return Result.success("已启动应用：$raw ($pkg)")
            }
        }

        // 3. Fuzzy match against installed launchable app labels
        val apps = queryLaunchableApps()
        val lower = raw.lowercase()
        val matched = apps.firstOrNull { (label, pkg) ->
            label.equals(raw, ignoreCase = true) || pkg.equals(raw, ignoreCase = true)
        } ?: apps.firstOrNull { (label, pkg) ->
            label.lowercase().contains(lower) || pkg.lowercase().contains(lower)
        } ?: return Result.failure(IllegalStateException("未找到可启动的应用：$raw"))

        val intent = pm.getLaunchIntentForPackage(matched.second)
            ?: return Result.failure(IllegalStateException("无法创建启动 Intent：${matched.second}"))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return Result.success("已启动应用：${matched.first} (${matched.second})")
    }

    fun listInstalledApps(limit: Int = 50): List<Pair<String, String>> =
        queryLaunchableApps().take(limit.coerceIn(1, 100))

    private fun queryLaunchableApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
                label to pkg
            }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }
}
