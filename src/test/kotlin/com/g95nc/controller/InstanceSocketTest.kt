package com.g95nc.controller

import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InstanceSocketTest {

    private val tempDir = createTempDirectory("g95nc-sock").toFile()
    private val socket = File(tempDir, "app.sock").toPath()

    @AfterTest
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    private fun rawConnection(): SocketChannel =
        SocketChannel.open(StandardProtocolFamily.UNIX).apply { connect(UnixDomainSocketAddress.of(socket)) }

    @Test
    fun aSecondLaunchReachesTheRunningInstance_evenOverASocketFileLeftByACrash() {
        socket.toFile().writeText("stale")
        val shown = CountDownLatch(1)
        val listening = InstanceSocket(socket).listen { shown.countDown() }
        assertNotNull(listening, "listening should work on this OS")
        try {
            assertTrue(InstanceSocket(socket).requestShow())
            assertTrue(shown.await(5, TimeUnit.SECONDS), "the running instance should get the request")
        } finally {
            listening.close()
        }
    }

    @Test
    fun onlyAShowMessageShowsTheDashboard() {
        val shows = AtomicInteger()
        val shown = CountDownLatch(1)
        val listening = InstanceSocket(socket).listen { shows.incrementAndGet(); shown.countDown() }
        assertNotNull(listening)
        try {
            rawConnection().use { it.write(ByteBuffer.wrap("nope".toByteArray())) }
            rawConnection().close()
            assertTrue(InstanceSocket(socket).requestShow())
            assertTrue(shown.await(5, TimeUnit.SECONDS))
            Thread.sleep(200) // give a wrongly counted earlier message time to land
            assertEquals(1, shows.get())
        } finally {
            listening.close()
        }
    }

    @Test
    fun aClientThatNeverSendsDoesNotBlockTheNextRequest() {
        val shown = CountDownLatch(1)
        val listening = InstanceSocket(socket).listen { shown.countDown() }
        assertNotNull(listening)
        val stalled = rawConnection()
        try {
            assertTrue(InstanceSocket(socket).requestShow())
            assertTrue(shown.await(5, TimeUnit.SECONDS))
        } finally {
            stalled.close()
            listening.close()
        }
    }

    @Test
    fun aLiveListenerIsNeverTakenOver() {
        val first = CountDownLatch(1)
        val listening = InstanceSocket(socket).listen { first.countDown() }
        assertNotNull(listening)
        try {
            assertNull(InstanceSocket(socket).listen { }, "a second listener on the same socket")
            assertTrue(InstanceSocket(socket).requestShow())
            assertTrue(first.await(5, TimeUnit.SECONDS), "the first listener still gets requests")
        } finally {
            listening.close()
        }
    }

    @Test
    fun requestShowFailsWhenNothingIsListening() {
        assertFalse(InstanceSocket(socket).requestShow())
    }

    @Test
    fun stoppingRemovesTheSocket() {
        val listening = InstanceSocket(socket).listen { }
        assertNotNull(listening)
        listening.close()
        assertFalse(socket.toFile().exists())
        assertFalse(InstanceSocket(socket).requestShow())
    }

    @Test
    fun createsAMissingParentFolder() {
        val nested = File(tempDir, "a/b/app.sock").toPath()
        val listening = InstanceSocket(nested).listen { }
        assertNotNull(listening)
        listening.close()
    }

    @Test
    fun listenReturnsNullWhenItCannotListen() {
        val blocker = File(tempDir, "file")
        blocker.writeText("not a folder")
        assertNull(InstanceSocket(File(blocker, "app.sock").toPath()).listen { })
    }
}
