package com.deposplit.ui.qr

import com.deposplit.value_objects.CipherSuite
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.random.Random

class QrFramesTest {

    // The same payload and digest are checked into iOS's QrFramesTests.swift and phon's
    // QrFramesSpec.scala, so all three split a payload into the very same frames.
    private val vectorPayload =
        "{\"v\":1,\"pseudonym\":\"Zoë \uD83D\uDD11\",\"filler\":\"" +
            (0 until 1200).map { 'a' + it % 26 }.joinToString("") + "\"}"
    private val vectorFramesSha256 = "bf30d6ee5e6dd218cb0b1d0d3bf55481fe950d35328b1698f83a6c63257deb1e"

    private fun fullSizePayload(pseudonym: String = "bob") = encodeQrPayload(
        pseudonym,
        Random(1).nextBytes(CipherSuite.current.verifyKeyLength),
        Random(2).nextBytes(CipherSuite.current.encKeyLength),
        "https://relay.example.com",
    )

    private fun QrFrameCollector.acceptAll(frames: List<String>) = frames.map(::accept).last()

    @Test
    fun `the fixed payload splits into the fixed frames`() {
        val frames = QrFrames.split(vectorPayload)
        assertEquals(3, frames.size)
        assertTrue(frames[0].startsWith("""deposplit:1/3:f609aedd8e2ca4e0:{"v":1,"pseudonym":"Zo\u00eb \ud83d\udd11","filler":"abc"""))
        val digest = MessageDigest.getInstance("SHA-256").digest(frames.joinToString("\n").toByteArray())
        assertEquals(vectorFramesSha256, digest.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun `a real payload survives real QR codes scanned in any order`() {
        val payload = fullSizePayload("Zoë \uD83D\uDD11")
        val scanned = QrFrames.split(payload).shuffled(Random(3)).map { frame ->
            val modules = QRCodeWriter().encode(frame, BarcodeFormat.QR_CODE, 400, 400)
            val pixels = IntArray(400 * 400) { if (modules[it % 400, it / 400]) 0 else 0xFFFFFF }
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(400, 400, pixels)))).text
        }
        val result = QrFrameCollector().acceptAll(scanned) as QrFrameCollector.Result.Complete
        assertEquals(decodeQrPayload(payload), decodeQrPayload(result.payload))
    }

    @Test
    fun `a repeated frame does not count twice`() {
        val frames = QrFrames.split(fullSizePayload())
        val collector = QrFrameCollector()
        repeat(3) { assertEquals(QrFrameCollector.Result.Collecting(1, frames.size), collector.accept(frames[4])) }
        assertEquals(QrFrameCollector.Result.Collecting(2, frames.size), collector.accept(frames[0]))
    }

    @Test
    fun `a frame of another payload starts over`() {
        val bob = QrFrames.split(fullSizePayload("bob"))
        val eve = QrFrames.split(fullSizePayload("eve"))
        val collector = QrFrameCollector()
        collector.acceptAll(bob.dropLast(1))
        assertEquals(QrFrameCollector.Result.Collecting(1, eve.size), collector.accept(eve.last()))
        val result = collector.acceptAll(eve.dropLast(1)) as QrFrameCollector.Result.Complete
        assertEquals("eve", decodeQrPayload(result.payload).pseudonym)
    }

    @Test
    fun `a sequence that does not match its id is dropped and can be read again`() {
        val frames = QrFrames.split(fullSizePayload())
        val collector = QrFrameCollector()
        val corrupted = listOf(frames[0].dropLast(1) + "!") + frames.drop(1)
        assertEquals(QrFrameCollector.Result.Collecting(0, frames.size), collector.acceptAll(corrupted))
        assertTrue(collector.acceptAll(frames) is QrFrameCollector.Result.Complete)
    }

    @Test
    fun `a foreign code is refused, but ignored once a sequence has begun`() {
        val frames = QrFrames.split(fullSizePayload())
        val collector = QrFrameCollector()
        for (foreign in listOf("https://example.com", "deposplit:0/9:0123456789abcdef:x", "deposplit:3/2:0123456789abcdef:x", fullSizePayload())) {
            assertEquals(QrFrameCollector.Result.NotAFrame, collector.accept(foreign))
        }
        collector.accept(frames[0])
        assertEquals(QrFrameCollector.Result.Collecting(1, frames.size), collector.accept("https://example.com"))
    }
}
