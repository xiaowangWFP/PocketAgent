package com.pocketagent.tools.system

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

data class ShellExecutionResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false
)

/**
 * Pluggable backend abstraction for [LocalShellTool].
 * Default implementation uses Android's built-in `/system/bin/sh` process.
 * A future privileged backend (e.g. Shizuku) can implement this interface
 * without changing tool policy, validation, or redaction logic.
 */
interface ShellBackend {
    val name: String
    val isPrivileged: Boolean
    suspend fun execute(command: String, workingDir: File, timeoutSec: Int): ShellExecutionResult
}

class LocalProcessShellBackend(
    private val maxOutputChars: Int = 16_000
) : ShellBackend {

    override val name: String = "local_process"
    override val isPrivileged: Boolean = false

    override suspend fun execute(
        command: String,
        workingDir: File,
        timeoutSec: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val shellBin = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "sh"
        var proc: Process? = null
        var readerThread: Thread? = null
        try {
            val started = ProcessBuilder(shellBin, "-c", command)
                .directory(workingDir)
                .redirectErrorStream(true)
                .start()
            proc = started

            val outputBuffer = StringBuilder()
            val reader = Thread {
                readStreamBoundedSafely(started.inputStream, outputBuffer, maxOutputChars)
            }.apply { isDaemon = true; start() }
            readerThread = reader

            val finished = started.waitFor(timeoutSec.toLong(), TimeUnit.SECONDS)
            if (!finished) {
                started.destroyForcibly()
                reader.interrupt()
                reader.join(500L)
                val partial = synchronized(outputBuffer) { outputBuffer.toString().trimEnd() }
                return@withContext ShellExecutionResult(exitCode = -1, output = partial, timedOut = true)
            }
            reader.join(1_000L)

            val rawOut = synchronized(outputBuffer) { outputBuffer.toString().trimEnd() }
            ShellExecutionResult(exitCode = started.exitValue(), output = rawOut, timedOut = false)
        } catch (e: CancellationException) {
            proc?.destroyForcibly()
            readerThread?.interrupt()
            throw e
        }
    }

    companion object {
        internal fun readStreamBoundedSafely(
            input: InputStream,
            outputBuffer: StringBuilder,
            maxChars: Int = 16_000
        ) {
            try {
                input.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(2048)
                    while (true) {
                        val n = reader.read(buf)
                        if (n <= 0) break
                        synchronized(outputBuffer) {
                            if (outputBuffer.length < maxChars) {
                                val remaining = maxChars - outputBuffer.length
                                outputBuffer.append(buf, 0, minOf(n, remaining))
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Expected IOException / InterruptedIOException when the process is forcibly destroyed or stream closed.
            }
        }
    }
}
