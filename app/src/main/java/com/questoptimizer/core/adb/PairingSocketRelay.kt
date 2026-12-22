package com.questoptimizer.core.adb

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * LibADB's pairing socket has no read timeout. This short-lived, loopback-only relay lets the
 * caller close both ends on a deadline, including during the TLS handshake. TLS remains end-to-end.
 */
internal class PairingSocketRelay(targetPort: Int) : Closeable {
    private val address = InetAddress.getByName("127.0.0.1")
    private val listener = ServerSocket()
    private val target = Socket()
    private val client = AtomicReference<Socket>()
    private val closed = AtomicBoolean(false)

    val port: Int get() = listener.localPort

    init {
        try {
            listener.bind(InetSocketAddress(address, 0), 1)
            target.connect(InetSocketAddress(address, targetPort), 3000)
            target.tcpNoDelay = true
            thread(name = "adb-pairing-relay", isDaemon = true) { acceptClient() }
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private fun acceptClient() {
        try {
            val accepted = listener.accept()
            client.set(accepted)
            listener.close()
            if (closed.get()) {
                accepted.close()
                return
            }
            accepted.tcpNoDelay = true
            thread(name = "adb-pairing-response", isDaemon = true) { forward(target, accepted) }
            forward(accepted, target)
        } catch (_: IOException) {
            close()
        }
    }

    private fun forward(from: Socket, to: Socket) {
        try {
            from.getInputStream().copyTo(to.getOutputStream())
            to.shutdownOutput()
        } catch (_: IOException) {
            close()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        runCatching { target.close() }
        runCatching { client.get()?.close() }
    }
}
