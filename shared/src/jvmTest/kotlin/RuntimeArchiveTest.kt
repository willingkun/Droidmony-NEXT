package droidmony

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.*

class RuntimeArchiveTest {
    private fun archive(): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(ByteArray(150000) { i -> i.toByte() }) }
        return out.toByteArray()
    }

    @Test fun readsThroughTrailer() {
        val data = archive()
        Firmware.checkArchive(data.inputStream())
        assertFailsWith<IOException> { Firmware.checkArchive(data.copyOf(data.size - 1).inputStream()) }
        data[data.lastIndex - 7] = (data[data.lastIndex - 7].toInt() xor 1).toByte()
        assertFailsWith<IOException> { Firmware.checkArchive(data.inputStream()) }
    }

    @Test fun closesBadHeader() {
        var closed = false
        val source = object : ByteArrayInputStream(byteArrayOf(0, 0)) {
            override fun close() { closed = true }
        }
        assertFailsWith<IOException> { Firmware.checkArchive(source) }
        assertTrue(closed)
    }

    @Test fun propagatesBlankAssetReadError() {
        val failure = IOException("")
        val source = object : InputStream() {
            val data = archive().inputStream()
            override fun read(): Int = if (data.available() > 32) data.read() else throw failure
        }
        assertSame(failure, assertFailsWith<IOException> { Firmware.checkArchive(source) })
    }
}
