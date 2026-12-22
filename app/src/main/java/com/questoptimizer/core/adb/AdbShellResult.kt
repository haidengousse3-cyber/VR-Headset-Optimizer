package com.questoptimizer.core.adb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

data class AdbShellResult(val stdout: String, val stderr: String, val exitCode: Int) {
    val isSuccessful: Boolean get() = exitCode == 0
}

/** Android shell protocol v2 uses a one-byte channel and a four-byte little-endian payload size. */
internal fun readShellResult(input: InputStream): AdbShellResult {
    val data = DataInputStream(input)
    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()
    while (true) {
        val channel = data.readUnsignedByte()
        val length = Integer.reverseBytes(data.readInt())
        if (length < 0 || length > MAX_SHELL_OUTPUT) throw IOException("Invalid ADB shell packet size")
        when (channel) {
            1, 2 -> {
                if (length > MAX_SHELL_OUTPUT - stdout.size() - stderr.size()) {
                    throw IOException("ADB shell output exceeds the 4 MiB limit")
                }
                val payload = ByteArray(length).also(data::readFully)
                (if (channel == 1) stdout else stderr).write(payload)
            }
            3 -> {
                if (length != 1) throw IOException("Invalid ADB shell exit packet")
                return AdbShellResult(
                    stdout.toString(Charsets.UTF_8.name()),
                    stderr.toString(Charsets.UTF_8.name()),
                    data.readUnsignedByte(),
                )
            }
            4 -> if (length != 0) throw IOException("Invalid ADB shell stdin packet")
            else -> throw IOException("Unexpected ADB shell packet channel $channel")
        }
    }
}

private const val MAX_SHELL_OUTPUT = 4 * 1024 * 1024
