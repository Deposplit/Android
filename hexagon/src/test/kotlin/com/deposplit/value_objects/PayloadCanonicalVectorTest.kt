package com.deposplit.value_objects

import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.signers.MLDSASigner
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Cross-platform interop vector for [PayloadCanonical.forOpen]'s byte construction — mirrors the
 * existing hand-derived SSS test vectors (`ShamirTest.kt` / `ShamirSecretSharingTests.swift`).
 * ML-DSA-65 sign/verify interop across BouncyCastle/CryptoKit is proven by iOS verifying these very
 * signatures; what this vector actually exercises is the *canonical byte construction* itself — a field-order or encoding slip
 * on any one platform would silently produce a different signature than the other three even though
 * each platform's own sign/verify round-trips fine internally.
 *
 * Identical fixed inputs, keypair, and expected outputs are checked into
 * `deposplit.com/hexagons/relay/src/test/scala/value_objects/PayloadCanonicalVectorTests.scala`,
 * `deposplit.com/hexagons/phon/src/test/scala/value_objects/svo/PayloadCanonicalVectorTests.scala`
 * and `iOS/hexagon/Tests/PayloadCanonicalVectorTests.swift`. All four must produce byte-identical
 * canonical bytes, and the three on BouncyCastle the same signature for the same 32-byte private key
 * seed. A public key is 1,952 bytes and a signature 3,309, so both are pinned by their SHA-256 here,
 * and iOS alone carries the signatures in full. They are signed in ML-DSA's deterministic mode, which
 * only these vectors use.
 */
class PayloadCanonicalVectorTest {

    // Private key seed: bytes 0x00..0x1f. Not a real identity — a fixed, reproducible fixture.
    private val privateKeySeed: ByteArray = ByteArray(32) { it.toByte() }
    private val expectedPublicKeySha256 = "d666806e11cee19a7c989f7445f90dd419cf4d2d51db8c0fdb4c0f0a542238c9"
    private val expectedSignatureSha256 = "c7cfbe39702d52857e69c6536b494e682ffdd92d36aa05d1a2d48d2f15926961"

    private val privateKey = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_65, privateKeySeed)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sign(canon: ByteArray): ByteArray {
        val signer = MLDSASigner()
        signer.init(true, privateKey)
        signer.update(canon, 0, canon.size)
        return signer.generateSignature()
    }

    private fun verifies(canon: ByteArray): Boolean {
        val verifier = MLDSASigner()
        verifier.init(false, privateKey.publicKeyParameters)
        verifier.update(canon, 0, canon.size)
        return verifier.verifySignature(sign(canon))
    }

    private val secretId: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val recipientKey: ByteArray = ByteArray(32) { 0x02 }
    // Any non-empty bytes will do: this vector checks the canonical construction, not the box that seals a label.
    private val sealedLabel = byteArrayOf(6, 7, 8, 9, 10)
    private val secretCreatedAt: Instant = Instant.parse("2026-01-01T00:00:00Z")
    private val ciphertext: ByteArray = byteArrayOf(1, 2, 3, 4, 5)
    // k/n, then mimeType — each appended at the end of the field sequence in turn, so the fields
    // above are byte-identical to the vector that predates them.
    private val k = 2
    private val n = 3
    private val mimeType = MimeType("text/plain")

    @Test
    fun `forOpen produces the fixed canonical bytes`() {
        val canon = PayloadCanonical.forOpen(secretId, ShareTransactionType.DEPOSIT, recipientKey, sealedLabel, secretCreatedAt, ciphertext, k, n, mimeType)
        val expected =
            "11111111-1111-1111-1111-111111111111\ndeposit\nAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI\nBgcICQo=\n1767225600000\nAQIDBAU=\n2\n3\ntext/plain"
        assertEquals(expected, String(canon, Charsets.UTF_8))
    }

    @Test
    fun `signing the canonical bytes with the fixed seed reproduces the fixed signature`() {
        val canon = PayloadCanonical.forOpen(secretId, ShareTransactionType.DEPOSIT, recipientKey, sealedLabel, secretCreatedAt, ciphertext, k, n, mimeType)
        assertEquals(expectedPublicKeySha256, sha256(privateKey.publicKeyParameters.encoded))
        assertEquals(expectedSignatureSha256, sha256(sign(canon)))
    }

    @Test
    fun `the fixed signature verifies against the fixed public key`() {
        val canon = PayloadCanonical.forOpen(secretId, ShareTransactionType.DEPOSIT, recipientKey, sealedLabel, secretCreatedAt, ciphertext, k, n, mimeType)
        assertTrue(verifies(canon))
    }

    // ── forOpen for a withdrawal — every optional field absent, so four trailing empty lines.

    private val expectedWithdrawalSignatureSha256 = "4f4e0726b30bf2783acf71bbc299f3faf2e28de470806acebe1070ac77e778f0"

    private fun withdrawalCanonical(): ByteArray =
        PayloadCanonical.forOpen(secretId, ShareTransactionType.WITHDRAWAL, recipientKey, sealedLabel, secretCreatedAt, null)

    @Test
    fun `forOpen for a withdrawal produces the fixed canonical bytes`() {
        val expected =
            "11111111-1111-1111-1111-111111111111\nwithdrawal\nAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI\nBgcICQo=\n1767225600000\n\n\n\n"
        assertEquals(expected, String(withdrawalCanonical(), Charsets.UTF_8))
    }

    @Test
    fun `signing the withdrawal canonical bytes with the fixed seed reproduces the fixed signature`() {
        assertEquals(expectedWithdrawalSignatureSha256, sha256(sign(withdrawalCanonical())))
    }

    // ── forRotation — same cross-platform-interop purpose as forOpen above, checked into
    // the relay's and iOS's PayloadCanonicalVectorTests. Uses the same fixed private key seed as
    // forOpen so both vectors are anchored to one known keypair.

    private val rotationRecipientKey: ByteArray = ByteArray(32) { 0x03 }
    private val newVerifyKey: ByteArray = ByteArray(32) { 0x04 }
    private val newEncKey: ByteArray = ByteArray(32) { 0x05 }
    // Appended as a 4th line; the fields above are byte-identical to the original vector.
    private val newCipherSuite = CipherSuite.current
    private val expectedRotationSignatureSha256 = "5f1aa7a41a1708003d7a8f0f04c86930c609b1a9853b087c3795b50940a246c8"

    @Test
    fun `forRotation produces the fixed canonical bytes`() {
        val canon = PayloadCanonical.forRotation(rotationRecipientKey, newVerifyKey, newEncKey, newCipherSuite)
        val expected =
            "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM\nBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQ\nBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQU\nmldsa65+xwing-v1"
        assertEquals(expected, String(canon, Charsets.UTF_8))
    }

    @Test
    fun `signing the rotation canonical bytes with the fixed seed reproduces the fixed signature`() {
        val canon = PayloadCanonical.forRotation(rotationRecipientKey, newVerifyKey, newEncKey, newCipherSuite)
        assertEquals(expectedRotationSignatureSha256, sha256(sign(canon)))
    }

    @Test
    fun `the fixed rotation signature verifies against the fixed public key`() {
        val canon = PayloadCanonical.forRotation(rotationRecipientKey, newVerifyKey, newEncKey, newCipherSuite)
        assertTrue(verifies(canon))
    }

    // ── forHeartbeat — same cross-platform-interop purpose as forOpen/forRotation
    // above, checked into the relay's PayloadCanonicalVectorTests. Uses the same fixed private
    // key seed so all three vectors are anchored to one known keypair.

    private val heartbeatOwnerKey: ByteArray = ByteArray(32) { 0x06 }
    // Deliberately out of sorted order in the fixture to prove forHeartbeat sorts before joining
    // — a naive pass-through would silently disagree with a platform that assembled the list
    // differently.
    private val heartbeatSecretIds: List<UUID> = listOf(
        UUID.fromString("33333333-3333-3333-3333-333333333333"),
        UUID.fromString("11111111-1111-1111-1111-111111111111"),
        UUID.fromString("22222222-2222-2222-2222-222222222222"),
    )
    // Appended as a 4th line, with milliseconds that are not zero.
    private val heartbeatEmittedAt: Instant = Instant.parse("2026-01-02T03:04:05.678Z")
    private val expectedHeartbeatSignatureSha256 = "3207ff73f5c23df3ef392bc89c2dbdf1c1b6422015072fb18ac7d7bda23334d3"

    @Test
    fun `forHeartbeat produces the fixed canonical bytes sorted regardless of input order`() {
        val canon = PayloadCanonical.forHeartbeat(heartbeatOwnerKey, heartbeatSecretIds, false, heartbeatEmittedAt)
        val expected =
            "BgYGBgYGBgYGBgYGBgYGBgYGBgYGBgYGBgYGBgYGBgY\n11111111-1111-1111-1111-111111111111,22222222-2222-2222-2222-222222222222,33333333-3333-3333-3333-333333333333\nfalse\n1767323045678"
        assertEquals(expected, String(canon, Charsets.UTF_8))
    }

    @Test
    fun `signing the heartbeat canonical bytes with the fixed seed reproduces the fixed signature`() {
        val canon = PayloadCanonical.forHeartbeat(heartbeatOwnerKey, heartbeatSecretIds, false, heartbeatEmittedAt)
        assertEquals(expectedHeartbeatSignatureSha256, sha256(sign(canon)))
    }

    @Test
    fun `the fixed heartbeat signature verifies against the fixed public key`() {
        val canon = PayloadCanonical.forHeartbeat(heartbeatOwnerKey, heartbeatSecretIds, false, heartbeatEmittedAt)
        assertTrue(verifies(canon))
    }

    // The same table is checked into the relay's, phon's and iOS's suites, so all four read any
    // timestamp's text to the same millisecond and write that millisecond back the same way.
    private val wireInstants = listOf(
        Triple("2026-10-29T07:27:35Z", 1793258855000L, "2026-10-29T07:27:35.000Z"),
        Triple("2026-10-29T07:27:35.457Z", 1793258855457L, "2026-10-29T07:27:35.457Z"),
        Triple("2026-10-29T07:27:35.457123Z", 1793258855457L, "2026-10-29T07:27:35.457Z"),
        Triple("2026-10-29T07:27:35.457999999Z", 1793258855457L, "2026-10-29T07:27:35.457Z"),
        Triple("2026-10-29T07:27:35.999999999Z", 1793258855999L, "2026-10-29T07:27:35.999Z"),
    )

    @Test
    fun `a wire timestamp is read to the millisecond, cut and never rounded`() {
        for ((text, epochMs, _) in wireInstants) {
            assertEquals(Instant.ofEpochMilli(epochMs), PayloadCanonical.parseWireInstant(text), text)
        }
    }

    @Test
    fun `a wire timestamp is written with exactly the three fractional digits a signature covers`() {
        for ((text, _, written) in wireInstants) {
            assertEquals(written, PayloadCanonical.wireInstant(Instant.parse(text)), text)
        }
    }

    @Test
    fun `a wire timestamp that is not ISO-8601 is not read`() {
        assertFailsWith<DateTimeParseException> { PayloadCanonical.parseWireInstant("2026-10-29 07:27:35.457") }
        assertFailsWith<DateTimeParseException> { PayloadCanonical.parseWireInstant("") }
    }
}
