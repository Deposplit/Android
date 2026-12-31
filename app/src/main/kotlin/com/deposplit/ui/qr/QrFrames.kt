package com.deposplit.ui.qr

import java.security.MessageDigest

/**
 * A contact payload spread over several QR codes shown one after the other in a loop.
 *
 * Post-quantum keys make the payload about 4.4 KB, and a single QR code holds 2,953 bytes at the very
 * most. A frame is `deposplit:<index>/<count>:<id>:<data>`: the index counts from 1, and the id is
 * the first 8 bytes of the whole payload's SHA-256 in hex, so frames of two payloads cannot be mixed
 * and a complete sequence can be checked.
 *
 * iOS's `QrFrames.swift` and phon's `QrFrames.scala` must split a payload into the very same frames.
 */
object QrFrames {
    /**
     * How long a frame stays on screen. Four changes a second are at most two flashes, below the three
     * that WCAG allows, so speeding this up is limited to 167 ms.
     */
    const val FRAME_MILLIS = 250L

    private const val MAX_DATA_CHARS = 500

    /** [json] is a [QrPayload] as [encodeQrPayload] writes it. */
    fun split(json: String): List<String> {
        val text = escapeNonAscii(json)
        val id = idOf(text)
        // Even lengths rather than a short last frame, so every code has the same number of modules.
        val chunks = text.chunked(ceilDiv(text.length, ceilDiv(text.length, MAX_DATA_CHARS)))
        return chunks.mapIndexed { i, data -> "deposplit:${i + 1}/${chunks.size}:$id:$data" }
    }

    internal fun idOf(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }

    /**
     * JSON allows any character of a string to be written as `\uXXXX`, so this changes nothing about
     * what the payload says. It keeps every frame plain ASCII: a pseudonym cannot be cut in the middle
     * of a character, and no scanner has to guess an encoding.
     */
    private fun escapeNonAscii(json: String): String =
        json.map { if (it.code < 0x80) it.toString() else "\\u%04x".format(it.code) }.joinToString("")

    private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b
}

/**
 * Puts the frames of [QrFrames] back together, in whatever order the camera catches them. Called from
 * the camera's thread and reset from the main one, hence synchronised.
 */
class QrFrameCollector {

    sealed interface Result {
        /** Not one of Deposplit's codes. */
        data object NotAFrame : Result

        data class Collecting(val collected: Int, val count: Int) : Result

        data class Complete(val payload: String) : Result
    }

    private var id = ""
    private var count = 0
    private val parts = mutableMapOf<Int, String>()

    /**
     * A frame of another payload starts over, since the other phone may have changed what it shows. Any
     * other code is ignored once a sequence has begun: it is merely in view too.
     */
    @Synchronized
    fun accept(raw: String): Result {
        val frame = FRAME.matchEntire(raw)
        val index = frame?.groupValues?.get(1)?.toInt() ?: 0
        val frameCount = frame?.groupValues?.get(2)?.toInt() ?: 0
        if (frame == null || index !in 1..frameCount) {
            return if (parts.isEmpty()) Result.NotAFrame else Result.Collecting(parts.size, count)
        }
        val frameId = frame.groupValues[3]
        if (frameId != id || frameCount != count) {
            reset()
            id = frameId
            count = frameCount
        }
        parts[index] = frame.groupValues[4]
        if (parts.size < count) return Result.Collecting(parts.size, count)

        val payload = (1..count).joinToString("") { parts.getValue(it) }
        val intact = QrFrames.idOf(payload) == id
        val collecting = Result.Collecting(0, count)
        reset()
        return if (intact) Result.Complete(payload) else collecting
    }

    @Synchronized
    fun reset() {
        id = ""
        count = 0
        parts.clear()
    }

    private companion object {
        // Two digits bound what a hostile code can make this device collect.
        val FRAME = Regex("""deposplit:(\d{1,2})/(\d{1,2}):([0-9a-f]{16}):([\x20-\x7e]+)""")
    }
}
