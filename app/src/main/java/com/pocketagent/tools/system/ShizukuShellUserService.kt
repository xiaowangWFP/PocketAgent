package com.pocketagent.tools.system

import android.content.Context
import android.os.Process
import androidx.annotation.Keep
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Remote privileged UserService loaded by Shizuku inside an `app_process` running as
 * ADB Shell (UID 2000) or Root (UID 0).
 *
 * Do NOT register this class as a `<service>` in AndroidManifest.xml.
 */
@Keep
class ShizukuShellUserService() : IShizukuShellService.Stub() {

    @Suppress("unused")
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun execCommand(
        command: String,
        workingDir: String,
        timeoutSec: Int,
        maxOutputChars: Int
    ): String {
        val safeTimeout = timeoutSec.coerceIn(1, 30)
        val safeMaxChars = maxOutputChars.coerceIn(512, 64_000)
        val dirFile = File(workingDir).let { f ->
            if (f.exists() && f.isDirectory) f else File("/")
        }
        val shellBin = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "sh"

        var proc: java.lang.Process? = null
        var readerThread: Thread? = null
        return try {
            val started = ProcessBuilder(shellBin, "-c", command)
                .directory(dirFile)
                .redirectErrorStream(true)
                .start()
            proc = started

            val outputBuffer = StringBuilder()
            val reader = Thread {
                LocalProcessShellBackend.readStreamBoundedSafely(
                    started.inputStream,
                    outputBuffer,
                    safeMaxChars
                )
            }.apply {
                isDaemon = true
                start()
            }
            readerThread = reader

            val finished = started.waitFor(safeTimeout.toLong(), TimeUnit.SECONDS)
            if (!finished) {
                started.destroyForcibly()
                reader.interrupt()
                reader.join(500L)
                val partial = synchronized(outputBuffer) { outputBuffer.toString().trimEnd() }
                encodeExecWireFormat(exitCode = -1, timedOut = true, output = partial)
            } else {
                reader.join(1_000L)
                val output = synchronized(outputBuffer) { outputBuffer.toString().trimEnd() }
                encodeExecWireFormat(exitCode = started.exitValue(), timedOut = false, output = output)
            }
        } catch (t: Throwable) {
            proc?.destroyForcibly()
            readerThread?.interrupt()
            encodeExecWireFormat(exitCode = -1, timedOut = false, output = "Shizuku shell 异常：${t.message}")
        }
    }

    companion object {
        fun encodeExecWireFormat(exitCode: Int, timedOut: Boolean, output: String): String =
            "$exitCode\n${if (timedOut) 1 else 0}\n$output"

        fun decodeExecWireFormat(raw: String): ShellExecutionResult {
            val firstNl = raw.indexOf('\n')
            if (firstNl < 0) {
                return ShellExecutionResult(exitCode = -1, output = raw, timedOut = false)
            }
            val secondNl = raw.indexOf('\n', firstNl + 1)
            if (secondNl < 0) {
                return ShellExecutionResult(exitCode = -1, output = raw, timedOut = false)
            }
            val exitCode = raw.substring(0, firstNl).trim().toIntOrNull()
                ?: return ShellExecutionResult(exitCode = -1, output = raw, timedOut = false)
            val timedOutFlag = raw.substring(firstNl + 1, secondNl).trim()
            if (timedOutFlag != "0" && timedOutFlag != "1") {
                return ShellExecutionResult(exitCode = -1, output = raw, timedOut = false)
            }
            val output = raw.substring(secondNl + 1)
            return ShellExecutionResult(
                exitCode = exitCode,
                output = output,
                timedOut = timedOutFlag == "1"
            )
        }
    }
}
