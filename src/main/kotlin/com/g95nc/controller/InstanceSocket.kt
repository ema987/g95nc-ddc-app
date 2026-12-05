package com.g95nc.controller

import java.io.Closeable
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

/**
 * Lets a second launch (e.g. the desktop shortcut clicked while the app sits in the tray) ask the
 * running instance to show its dashboard, instead of showing "Already running".
 *
 * A Unix-domain socket next to [SingleInstanceLock]'s lock file: supported by the bundled JDK on
 * Windows 10 1803+, macOS and Linux, needs no network port (so no firewall prompt), and lives in
 * the user's own config folder.
 */
class InstanceSocket(private val socketPath: Path) {

    /**
     * Running instance: starts listening; [onShow] runs on a background thread for each request.
     * Returns a handle that stops listening, or null if listening isn't possible here - including
     * when another instance is already listening on [socketPath], which is never taken over.
     * A socket file nobody answers on (left by a crash) is replaced.
     */
    fun listen(onShow: () -> Unit): Closeable? = try {
        if (someoneIsListening()) {
            null
        } else {
            Files.createDirectories(socketPath.parent)
            Files.deleteIfExists(socketPath)
            val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
            server.bind(UnixDomainSocketAddress.of(socketPath))
            thread(isDaemon = true, name = "instance-socket") { serve(server, onShow) }
            Closeable {
                try { server.close() } catch (e: Exception) { }
                try { Files.deleteIfExists(socketPath) } catch (e: Exception) { }
            }
        }
    } catch (e: Exception) {
        null
    }

    /** Second launch: asks the running instance to show its dashboard. False if it couldn't be
     * reached (e.g. an older version without this is running), so the caller can fall back. */
    fun requestShow(): Boolean = try {
        SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
            channel.connect(UnixDomainSocketAddress.of(socketPath))
            channel.write(ByteBuffer.wrap(SHOW.toByteArray(Charsets.US_ASCII)))
        }
        true
    } catch (e: Exception) {
        false
    }

    /** Each connection is read on its own thread, so one that never sends or closes can't hold up
     * the next request. */
    private fun serve(server: ServerSocketChannel, onShow: () -> Unit) {
        while (server.isOpen) {
            val channel = try {
                server.accept()
            } catch (e: Exception) {
                if (!server.isOpen) break
                Thread.sleep(ACCEPT_RETRY_MS) // a failing accept() mustn't spin the CPU
                continue
            }
            thread(isDaemon = true, name = "instance-socket-request") {
                try {
                    channel.use { if (readMessage(it) == SHOW) onShow() }
                } catch (e: Exception) {
                    // A broken connection is just ignored.
                }
            }
        }
    }

    /** Connects and closes without sending anything, which the listener ignores. */
    private fun someoneIsListening(): Boolean = try {
        SocketChannel.open(StandardProtocolFamily.UNIX).use { it.connect(UnixDomainSocketAddress.of(socketPath)) }
        true
    } catch (e: Exception) {
        false
    }

    private fun readMessage(channel: SocketChannel): String {
        val buffer = ByteBuffer.allocate(64)
        while (buffer.hasRemaining() && channel.read(buffer) > 0) { /* read until EOF or full */ }
        return String(buffer.array(), 0, buffer.position(), Charsets.US_ASCII).trim()
    }

    companion object {
        private const val SHOW = "show"
        private const val ACCEPT_RETRY_MS = 200L
    }
}
