package com.g95nc.controller

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant

/**
 * Records uncaught exceptions to a file in the user's config folder.
 *
 * Packaged Windows builds (jpackage) run without a console and turn any exception escaping `main`
 * into a generic "Failed to launch JVM" dialog with no stack trace. Writing the real exception
 * here gives users and developers something concrete to inspect.
 */
class CrashLogger(val logFile: File) {

    fun record(threadName: String, throwable: Throwable): File? = try {
        logFile.parentFile?.mkdirs()
        val stack = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }.toString()
        val entry = buildString {
            appendLine("=== ${AppInfo.NAME} ${AppInfo.VERSION} crash @ ${Instant.now()} ===")
            appendLine("OS: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})")
            appendLine("Java: ${System.getProperty("java.version")} (${System.getProperty("java.vendor")})")
            appendLine("Thread: $threadName")
            append(stack)
            if (!stack.endsWith('\n')) appendLine()
            appendLine()
        }
        if (logFile.exists() && logFile.length() > MAX_LOG_BYTES) {
            logFile.writeText(entry)
        } else {
            logFile.appendText(entry)
        }
        logFile
    } catch (_: Throwable) {
        null
    }

    companion object {
        private const val MAX_LOG_BYTES = 256 * 1024L
    }
}
