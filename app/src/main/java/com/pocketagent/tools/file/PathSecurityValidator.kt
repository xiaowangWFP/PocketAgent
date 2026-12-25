package com.pocketagent.tools.file

import java.io.File

/**
 * Code-level hard guardrail preventing path traversal or writes into system / app-private dirs.
 * Does not rely on LLM cooperation.
 */
class PathSecurityValidator(
    allowedRootPath: String = "/storage/emulated/0",
    private val additionalAllowedRoots: List<String> = emptyList(),
    sandboxRootPath: String = "$allowedRootPath/Documents/PocketAgent/Sandbox",
    private val allowHiddenDirsProvider: () -> Boolean = { false }
) {
    val allowedRootCanonical: String = normalizeSep(File(allowedRootPath).canonicalPath)
    val sandboxRootCanonical: String = normalizeSep(File(sandboxRootPath).canonicalPath)
    private val extraRootsCanonical: List<String> = additionalAllowedRoots.map {
        normalizeSep(File(it).canonicalPath)
    }

    private fun normalizeSep(path: String): String =
        path.replace('\\', '/').trimEnd('/').ifEmpty { "/" }

    private fun isWindowsAbsolute(path: String): Boolean =
        Regex("^[a-zA-Z]:[/\\\\]").containsMatchIn(path)

    private val blockedPrefixes = listOf(
        "/system",
        "/data",
        "/proc",
        "/sys",
        "/dev",
        "/vendor",
        "/apex",
        "/odm",
        "/product",
        "/root",
        "/sbin"
    )

    private val blockedRelativeSubpaths = listOf(
        "Android/data",
        "Android/obb",
        "Android/sandbox"
    )

    fun expandShortcut(rawPath: String): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return "$allowedRootCanonical/Download"
        val lower = trimmed.lowercase()
        return when {
            lower == "download" || lower == "downloads" || lower == "下载" -> "$allowedRootCanonical/Download"
            lower == "documents" || lower == "docs" || lower == "文档" -> "$allowedRootCanonical/Documents"
            lower == "pictures" || lower == "相册" -> "$allowedRootCanonical/Pictures"
            lower == "screenshots" || lower == "截图" -> {
                val dcim = File("$allowedRootCanonical/DCIM/Screenshots")
                if (dcim.exists()) normalizeSep(dcim.absolutePath) else "$allowedRootCanonical/Pictures/Screenshots"
            }
            lower == "weixin" || lower == "wechat" || lower == "微信" -> "$allowedRootCanonical/Download/WeiXin"
            lower == "dcim" -> "$allowedRootCanonical/DCIM"
            lower == "sandbox" || lower == "沙箱" -> sandboxRootCanonical
            lower.startsWith("sandbox/") -> "$sandboxRootCanonical/${trimmed.substringAfter('/')}"
            trimmed.startsWith("~/") -> "$allowedRootCanonical/${trimmed.removePrefix("~/")}"
            trimmed.startsWith("/sdcard/") -> "$allowedRootCanonical/${trimmed.removePrefix("/sdcard/")}"
            trimmed == "/sdcard" -> allowedRootCanonical
            !trimmed.startsWith("/") && !isWindowsAbsolute(trimmed) -> "$allowedRootCanonical/$trimmed"
            else -> trimmed
        }
    }

    fun validateReadPath(rawPath: String): Result<File> = validate(rawPath, forWrite = false)

    fun validateWritePath(rawPath: String): Result<File> = validate(rawPath, forWrite = true)

    fun isInsideSandbox(rawPath: String): Boolean {
        val expanded = expandShortcut(rawPath)
        val canonical = runCatching { normalizeSep(File(expanded).canonicalPath) }
            .getOrElse { return false }
        return canonical == sandboxRootCanonical || canonical.startsWith("$sandboxRootCanonical/")
    }

    private fun validate(rawPath: String, forWrite: Boolean): Result<File> {
        val expanded = expandShortcut(rawPath)
        if (rawPath.contains('\u0000')) {
            return Result.failure(SecurityException("路径包含非法空字节"))
        }
        val canonicalRaw = runCatching { File(expanded).canonicalPath }
            .getOrElse { return Result.failure(SecurityException("无法解析路径：$rawPath")) }
        val canonical = normalizeSep(canonicalRaw)

        // Check hard OS blacklists (handles both raw Unix-style paths and canonical paths)
        val rawNorm = normalizeSep(expanded)
        for (prefix in blockedPrefixes) {
            if (canonical == prefix || canonical.startsWith("$prefix/") ||
                rawNorm == prefix || rawNorm.startsWith("$prefix/")
            ) {
                return Result.failure(SecurityException("安全拦截：禁止访问系统目录 $prefix"))
            }
        }

        // Check allowed root containment (normalizes `..` traversal automatically via canonicalPath)
        val matchedRoot = (listOf(allowedRootCanonical) + extraRootsCanonical).firstOrNull { root ->
            canonical == root || canonical.startsWith("$root/")
        }
        if (matchedRoot == null) {
            return Result.failure(SecurityException("安全拦截：路径超出允许的存储范围 ($canonical)"))
        }

        val relative = canonical.removePrefix(matchedRoot).trimStart('/')
        for (sub in blockedRelativeSubpaths) {
            if (relative.equals(sub, ignoreCase = true) ||
                relative.startsWith("$sub/", ignoreCase = true)
            ) {
                return Result.failure(SecurityException("安全拦截：禁止访问受保护目录 $sub"))
            }
        }

        // Prevent hidden system/root-level destructive writes
        if (forWrite) {
            if (canonical == matchedRoot) {
                return Result.failure(SecurityException("安全拦截：禁止直接修改存储根目录"))
            }
            val segments = relative.split('/')
            val forbiddenAppInternal = segments.any {
                it.equals(".trash", ignoreCase = true) ||
                    it.equals("shared_prefs", ignoreCase = true) ||
                    it.equals("databases", ignoreCase = true)
            }
            if (forbiddenAppInternal) {
                return Result.failure(SecurityException("安全拦截：禁止写入应用受保护内部目录 ($relative)"))
            }
            if (!allowHiddenDirsProvider() && segments.any { it.startsWith('.') && it != ".nomedia" }) {
                return Result.failure(SecurityException("安全拦截：禁止写入隐藏系统目录 ($relative)"))
            }
        }

        return Result.success(File(canonicalRaw))
    }
}
