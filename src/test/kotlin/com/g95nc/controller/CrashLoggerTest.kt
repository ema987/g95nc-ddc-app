package com.g95nc.controller

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CrashLoggerTest {
    private lateinit var tempDir: File

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("g95nc-crash-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun record_writesStackTraceAndMetadataToCrashLog() {
        val logFile = File(tempDir, "nested/crash.log")
        val logger = CrashLogger(logFile)

        val written = logger.record("main", IllegalStateException("simulated boom"))

        assertNotNull(written)
        assertTrue(logFile.exists())
        val text = logFile.readText()
        assertTrue(text.contains("Thread: main"))
        assertTrue(text.contains("IllegalStateException: simulated boom"))
        assertTrue(text.contains("CrashLoggerTest"))
    }
}
