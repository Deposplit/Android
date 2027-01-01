/*
 * The MIT License
 *
 * Copyright (c) 2026-2027 Squeng AG
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */

package com.deposplit.driving_adapters

import com.deposplit.driven_ports.IdentityStore
import com.deposplit.value_objects.CipherSuite
import com.deposplit.value_objects.KeyPairMaterial
import com.deposplit.value_objects.TransportSuite
import com.deposplit.value_objects.UnsupportedTransportSuiteException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.bouncycastle.pqc.crypto.xwing.XWingPrivateKeyParameters
import java.security.MessageDigest
import java.util.Base64

/** In-memory IdentityStore — no Keystore/file I/O needed for these tests. */
private class InMemoryIdentityStore : IdentityStore {
    private var registered = false
    private var _pseudonym = ""
    private var _verifyKey = ByteArray(0)
    private var _signKey = ByteArray(0)
    private var _encKey = ByteArray(0)
    private var _decKey = ByteArray(0)
    private var _previousDecKey: ByteArray? = null
    private var _identityCreatedAt: java.time.Instant? = null

    override fun isRegistered() = registered

    override fun save(pseudonym: String, verifyKey: ByteArray, signKey: ByteArray, encKey: ByteArray, decKey: ByteArray) {
        this._pseudonym = pseudonym
        this._verifyKey = verifyKey
        this._signKey = signKey
        this._encKey = encKey
        this._decKey = decKey
        this._previousDecKey = null
        // Mirrors the real adapters: registration starts a new identity, rotation continues one.
        this._identityCreatedAt = java.time.Instant.now()
        registered = true
    }

    override fun rotate(verifyKey: ByteArray, signKey: ByteArray, encKey: ByteArray, decKey: ByteArray) {
        this._previousDecKey = _decKey
        this._verifyKey = verifyKey
        this._signKey = signKey
        this._encKey = encKey
        this._decKey = decKey
    }

    override fun pseudonym() = _pseudonym
    override fun verifyKey(): ByteArray? = _verifyKey
    override fun signKey() = _signKey
    override fun encKey(): ByteArray? = _encKey
    override fun decKey() = _decKey
    override fun previousDecKey() = _previousDecKey
    override fun identityCreatedAt(): java.time.Instant? = _identityCreatedAt
}

/**
 * Mirrors deposplit.com's PublicKeyTests valid/tampered/wrong-key trio, for
 * [IdentityService.verify] — the recipient-side counterpart of the server's `PublicKey.verify`,
 * used to independently re-verify senderSignature/recipientSignature (see
 * [com.deposplit.value_objects.PayloadCanonical]).
 */
class IdentityServiceVerifyTest {

    private fun newIdentity(): IdentityService {
        val svc = IdentityService(InMemoryIdentityStore())
        svc.register("test")
        return svc
    }

    @Test
    fun `verify returns true for a valid signature`() {
        val alice = newIdentity()
        val message = "hello deposplit".encodeToByteArray()
        val sig = alice.sign(message)
        assertTrue(alice.verify(message, sig, alice.verifyKey()!!))
    }

    @Test
    fun `verify returns false for a tampered message`() {
        val alice = newIdentity()
        val message = "hello deposplit".encodeToByteArray()
        val sig = alice.sign(message)
        val tampered = "hello depospliz".encodeToByteArray()
        assertFalse(alice.verify(tampered, sig, alice.verifyKey()!!))
    }

    @Test
    fun `verify returns false when checked against a different key`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val message = "hello deposplit".encodeToByteArray()
        val sig = alice.sign(message)
        assertFalse(bob.verify(message, sig, bob.verifyKey()!!))
    }

    // -------------------------------------------------------------------------
    // generateNewKeyPair() / activateKeyPair() — the identity-regeneration trigger
    // -------------------------------------------------------------------------

    @Test
    fun `signing the same message twice gives two signatures, and both verify`() {
        val alice = newIdentity()
        val message = "hello deposplit".encodeToByteArray()
        val first = alice.sign(message)
        val second = alice.sign(message)
        assertFalse(first.contentEquals(second))
        assertTrue(alice.verify(message, first, alice.verifyKey()!!))
        assertTrue(alice.verify(message, second, alice.verifyKey()!!))
    }

    @Test
    fun `a generated identity has the current suite's key lengths, and private keys that are 32-byte seeds`() {
        val material = newIdentity().generateNewKeyPair()
        assertEquals(CipherSuite.current.verifyKeyLength, material.verifyKey.size)
        assertEquals(CipherSuite.current.encKeyLength, material.encKey.size)
        assertEquals(32, material.signKey.size)
        assertEquals(32, material.decKey.size)
    }

    @Test
    fun `generateNewKeyPair does not touch storage`() {
        val alice = newIdentity()
        val originalVerifyKey = alice.verifyKey()!!
        val originalEncKey = alice.encKey()!!
        val candidate = alice.generateNewKeyPair()
        assertTrue(!candidate.verifyKey.contentEquals(originalVerifyKey))
        assertTrue(!candidate.encKey.contentEquals(originalEncKey))
        // Unpersisted — the live identity hasn't moved.
        assertTrue(alice.verifyKey()!!.contentEquals(originalVerifyKey))
        assertTrue(alice.encKey()!!.contentEquals(originalEncKey))
    }

    @Test
    fun `activateKeyPair persists the new keys and preserves the pseudonym`() {
        val alice = newIdentity()
        val candidate = alice.generateNewKeyPair()
        alice.activateKeyPair(candidate)
        assertTrue(alice.verifyKey()!!.contentEquals(candidate.verifyKey))
        assertTrue(alice.encKey()!!.contentEquals(candidate.encKey))
        assertTrue(alice.pseudonym() == "test")
    }

    // A share is sealed to whichever encKey the holder advertised at deposit time. If rotating
    // destroyed the matching decKey outright, a holder who rotates between a deposit and their
    // pickup could never collect it — the row would stay pending and every later poll would fail
    // identically.

    @Test
    fun `decrypt falls back to the decKey displaced by the last rotation`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val share = "one share".encodeToByteArray()
        val sealedToAlicesOldKey = bob.encrypt(share, alice.encKey()!!)

        alice.activateKeyPair(alice.generateNewKeyPair())

        assertTrue(alice.decrypt(sealedToAlicesOldKey).contentEquals(share))
    }

    @Test
    fun `decrypt does not reach back past one generation`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val sealedToAlicesOldestKey = bob.encrypt("one share".encodeToByteArray(), alice.encKey()!!)

        alice.activateKeyPair(alice.generateNewKeyPair())
        alice.activateKeyPair(alice.generateNewKeyPair())

        // Deliberate: one generation covers the deposit-to-pickup window, and no more key material
        // than that lingers at rest.
        assertFailsWith<Exception> { alice.decrypt(sealedToAlicesOldestKey) }
    }

    @Test
    fun `sealing involves no key of the sender's own`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val sealedBeforeAlicesRotations = alice.encrypt("outgoing".encodeToByteArray(), bob.encKey()!!)
        alice.activateKeyPair(alice.generateNewKeyPair())
        alice.activateKeyPair(alice.generateNewKeyPair())

        // Bob never needs Alice's key to open it, so however often she rotates, what she sealed opens.
        assertTrue(bob.decrypt(sealedBeforeAlicesRotations).contentEquals("outgoing".encodeToByteArray()))
    }

    // The property the retained deposits rest on: a box sealed for a holder stays closed to the owner.
    @Test
    fun `a sender cannot open a box she sealed for somebody else`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val sealed = alice.encrypt("Bob's share".encodeToByteArray(), bob.encKey()!!)

        assertFailsWith<Exception> { alice.decrypt(sealed) }
    }

    @Test
    fun `a box is the tag the encapsulated key and the ciphertext with a fresh ephemeral key each time`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val plaintext = "shhh".encodeToByteArray()
        val first = alice.encrypt(plaintext, bob.encKey()!!)
        val second = alice.encrypt(plaintext, bob.encKey()!!)

        assertEquals(1 + 1120 + plaintext.size + 16, first.size)
        assertFalse(first.copyOfRange(1, 1121).contentEquals(second.copyOfRange(1, 1121)))
    }

    @Test
    fun `registering a fresh identity drops the retained key`() {
        val store = InMemoryIdentityStore()
        val alice = IdentityService(store)
        alice.register("test")
        val bob = newIdentity()
        val sealedToAlicesOldKey = bob.encrypt("one share".encodeToByteArray(), alice.encKey()!!)
        alice.activateKeyPair(alice.generateNewKeyPair())

        // Registration is a new identity, not a continuation of the old one, so nothing carries over.
        alice.register("test")

        assertFailsWith<Exception> { alice.decrypt(sealedToAlicesOldKey) }
    }

    @Test
    fun `sign after activateKeyPair verifies against the new key not the old`() {
        val alice = newIdentity()
        val oldVerifyKey = alice.verifyKey()!!
        val candidate = alice.generateNewKeyPair()
        alice.activateKeyPair(candidate)
        val message = "post-rotation message".encodeToByteArray()
        val sig = alice.sign(message)
        assertTrue(alice.verify(message, sig, candidate.verifyKey))
        assertFalse(alice.verify(message, sig, oldVerifyKey))
    }

    // -------------------------------------------------------------------------
    // encrypt()/decrypt() suite-tag wire format
    // -------------------------------------------------------------------------

    @Test
    fun `encrypt prepends the current TransportSuite tag and decrypt round-trips`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val plaintext = "a share of a secret".encodeToByteArray()

        // Alice (sender) encrypts to Bob's public enc key; Bob (recipient) decrypts with his own
        // private key + Alice's public enc key — the same static-static DH shape ShareService uses.
        val ciphertext = alice.encrypt(plaintext, bob.encKey()!!)

        assertEquals(TransportSuite.current.tag, ciphertext[0])
        val decrypted = bob.decrypt(ciphertext)
        assertTrue(decrypted.contentEquals(plaintext))
    }

    @Test
    fun `decrypt throws UnsupportedTransportSuiteException for an unrecognized suite tag`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val ciphertext = alice.encrypt("hi".encodeToByteArray(), bob.encKey()!!)
        val tampered = byteArrayOf(0x7f) + ciphertext.copyOfRange(1, ciphertext.size)

        assertFailsWith<UnsupportedTransportSuiteException> {
            bob.decrypt(tampered)
        }
    }

    @Test
    fun `decrypt throws UnsupportedTransportSuiteException for a box of the retired X25519 construction`() {
        val bob = newIdentity()
        val retired = byteArrayOf(2) + ByteArray(32 + 4 + 16) { 0x01 }

        assertFailsWith<UnsupportedTransportSuiteException> { bob.decrypt(retired) }
    }

    @Test
    fun `decrypt throws UnsupportedTransportSuiteException for empty ciphertext`() {
        val alice = newIdentity()
        val bob = newIdentity()

        assertFailsWith<UnsupportedTransportSuiteException> {
            bob.decrypt(ByteArray(0))
        }
    }

    // Sealed labels — the same box as a share, under a key derivation of its own.

    @Test
    fun `sealLabel then openLabel round-trips`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val sealed = alice.sealLabel("Bitcoin seed \uD83D\uDD11", bob.encKey()!!)

        assertEquals(TransportSuite.current.tag, sealed[0])
        assertEquals("Bitcoin seed \uD83D\uDD11", bob.openLabel(sealed))
    }

    @Test
    fun `a sealed label does not carry its text in the clear`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val plaintext = "Bitcoin seed".encodeToByteArray().toList()
        val sealed = alice.sealLabel("Bitcoin seed", bob.encKey()!!).toList()

        assertFalse(sealed.windowed(plaintext.size).any { it == plaintext })
    }

    @Test
    fun `a share box does not open as a label nor a label box as a share`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val shareBox = alice.encrypt("one share".encodeToByteArray(), bob.encKey()!!)
        val labelBox = alice.sealLabel("one label", bob.encKey()!!)

        assertFailsWith<Exception> { bob.openLabel(shareBox) }
        assertFailsWith<Exception> { bob.decrypt(labelBox) }
    }

    @Test
    fun `openLabel falls back to the decKey displaced by the last rotation`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val sealedToAlicesOldKey = bob.sealLabel("passport", alice.encKey()!!)

        alice.activateKeyPair(alice.generateNewKeyPair())

        assertEquals("passport", alice.openLabel(sealedToAlicesOldKey))
    }

    // Cross-platform box vectors — a share and a label, each sealed once by BouncyCastle and once by
    // CryptoKit to one fixed recipient key. HPKE encapsulates afresh for every box, so a box cannot be
    // reproduced byte for byte; what each platform proves is that it opens what the other library
    // sealed. phon's IdentityServiceVerifyTests.scala has the same four boxes, and iOS's
    // IdentityServiceVerifyTests.swift the two from BouncyCastle. Those from CryptoKit were sealed by
    // iOS's own IdentityService.

    private val vectorRecipientDecKey = ByteArray(32) { (0x20 + it).toByte() }
    private val vectorRecipientEncKey = XWingPrivateKeyParameters(vectorRecipientDecKey).publicKeyParameters.encoded
    private val vectorRecipientEncKeySha256 = "a1f324bc0701f1234fbba7b11901023b3644f3bb8c6eb4ee4368d7e859eb6228"
    private val bouncyCastleShareBox = base64(
        """
        A7HyZ+5ylSC5TW9t0y4FqHZcAdHe7+b8w09Mkm9GhzBgRa7dzRHubp6mel1TSMmuXvFlM98lbHjCUyuZCwfM+w5YXWfZbAPdwVfI
        +fs+ffCMU6TIak12f4qkXlzc8VwKg2XOhRkqQ254GFr6/zByeVi+yhpgPIQNHmk0tdCqrBOHyTVhLNsZF6a5mghJJHLuGDljoQmv
        rxvUETR9Qil+PuCHnRPYQJC8vpfLo4+9QmdVYSSm90nAM+6f//szQZ1cMKMImCSLPjFtRrykugHFUmYuosBrNUaGHXC2V0biki8i
        ZfuWJUfYzHbcnglWO/o7Jyij5V+C+V2GPAKjqYDNT764K3s5d8hWFJ3lICtp/2rZ8k/QYbZPjmJcQKhHTbziscVXUmpnQX/3z/xM
        N8Jmv2M4TjT8hrqjjo0LhuxWyHCDLydin1clUz/m5ePhkk1Am/qA43wdvlpRJFmjL5u9paIPNuTd+u+2a/Cl/gy7PohTJlPbSX3E
        /FG1RhN/vsHSGwfK17OZOh1MvniZFNKY7NGhP58Z5kxd0C6v3Ofe7mOG3xhBqQG/OpP/v+hftI7JxIn9CetGm+viYCmC0vmzV+dr
        ftxtB1K68yAZVx6yR4ifr9CL2vvJ4QQFtIp7Z97jJf4+7nmSLgqY5y0+IqFNh7XgffkGG5IQBUrhiNk3fps29BJLI3BmriPKr56b
        /K6pnpYBm4eeJ/cCXkazGt6Ou7gcCJCDkM/R2fmOZ2vx7YHuxnrTCAZWxaymRnZ1uHnB4SJEtkfXw17Gjkyw1eUHPe6C7wZxGiU7
        eqO6QR8INcUzN46IR1B+xpZ79Rq+pK7jJS2inY1zPOq8eaT54ZLT8rYEJDae6/GiK74uhDIW0zwUjZwzaRHQQWYLHloIL5dQRUf3
        sCA+8LGUCPerR3z8QjsmFxKax76ZKgnjay1O5SC/b2Uacieyin6dCp201gaeFoebfmM5R5uIwALEGP+Yn0MnuQULO9dWzEibZe0D
        v8s7yp4xOXp+nfHQUlMlCm8uOmUL3rOcWglnwe1lELxJtPt0A/VVnUXU6+F8gLNUaeqRlxX8ckCroCOP0e+LhI16ZEMDSSyMn5sF
        doMq8JfCuwsMSEYUMaX5siUDeaDzYUBqSHiUuYlMKXrovGsWLu+oZeE3+p2/PzIgVjU4X/aAMihQQZUKAk6eNbK8UvYPctT8HZXW
        lZP3yR4AmRvHXKCfOs7LCo/Mm7lh7eJpuSgZk15sFNwg5fq4bRITUe3wsSJOK83lIL7KwpS8asf0BV7msp/GlGvc3Ahx2NnMe5bm
        4bryni1GVeZnoQ+ZfXmvR3DScc8A2yJZ83wTqsIwwU5Mf6afxFVCeOD/ar35r7qsAHedeP6MQoEDwABJ+oDEr+Hc9PSdpDZH2nH3
        bz3z/jwhpcX/4LWl2RpU83wQ+nM6K383rMC8hmMv026iWISbNuK3CjIYv23tqVBZpxSfxoctF3wRljcQnHj1evprYGDX7h+AU4cQ
        YkI5u85smPVI4bCwYR6TSceU4Dc0Vl4bGqxLVkHJVQ==
        """
    )
    private val bouncyCastleLabelBox = base64(
        """
        AzM7wvqKccyScSWF9WYO3G4AWBD46lYQfEmp2Ijq49eUUhkRKiT30L2wMJJ2OjtGfuJ5tOFRyydveubk0Es08KXr5gKuvIQoa9JQ
        As4cDQwlfUXiwX8aO2Esd6FrDhStwQsBzwsXiRIOwSLSwf0XqNElt7rZMaZFF7VqsWk7MFnAWXdcnjR+gV0Lo4r89JVlYhURkXqM
        Q7W9p4Jki6a4N3MRlZ6N+3SWWuF5oXRohe/4UaHdBMwI3EBJbkaAZ5eCskYxf08JchBGAj1xQN3JOS8KJ5eWy/Xohy8egzDMqNCL
        jOgW+XVIqf68DFQOQEo5lokL74trnYxvJWvwiTiA/MyDIuUpNPme8OZr+iC76nu9yXyD5TW8N3djMzV2LwuN+qsYHBAwznOOWLJc
        Pzn9LbS+/RyURYCSe5wByfzSyV+hvIjfX2DW2IQ7R6nhv4WKKDn0CKfIDFA8odNVElKP74FmaG9GvNlQLDLtNhdmD/JkNie4pxo4
        IffCZW04dfmAPp9lQa0MKiUlwdedxyQrhgiTRwSeOdudOOvX5EUvT1ID01jnNp0eqkBazRbravyJ+D8rc82i/SedQp8B/qVdWYgq
        mPkQ00nPffDgkqa69StCx01OR1oIBaHjzFM8/liqmO5+XI9nnPif+qDbkl2+QqF26TwoOxeWp16dEEbS2CIbSW8rooUZHpYDR2XB
        uQurOMLDXycyOGjCr0mc7hUDWMjiI2LBpOYauZ29D/hzE2UJAwVWRUUX12chByq6L5U+4ne93YRuqnEingNGXxogc8ffU1ZkvoIH
        dZ888nDx7Q4MYxrovVksspBDBhr15N82cLqiuqV7udorEE8EIPphjq4FZQaNXlXsngoF52Ex2fEb98jBmHPnMuFgmuB6eC1RoVBP
        CLK5/RoMc9HUIEZp1bWXsBshqCaTveDNrDP0cQLXEyKbCWICe++msp46a/XpDlJcgLVS6tpq/2oFx3VVObzXAu9eAWzsMJzN7+Fn
        RYmDngOXYZp7dhbiJNA45ApYz1dc97R0lY9MwiKu2JYFsBkks3njt7BFk9BeMgz8ACJE7g685jdunAe6KUwuEk7tGNZFPNWrlmyv
        fP3zAPA/DE79e7agFaO1hZGEyKIxBYwBYSgfabLSTvEYnqmS8aqYBQns/GA7IQqJEqgrfMgjGsYhNCHDppiNwGPuHaVC8H9ZwEY9
        z748uAkm/PbeuPon4sR+X81yhiE7f+NUUyrp5Qt4K2HJYa4Vox76AflQmrtlz4jHmx+K5AM94AFyHl4OPJ1crdQnFnwcQuiH2L4p
        /RNtjb6LZR/HpzkeSF4WMHGNZcor9DGJTrgei4PTTo+HIaetKxt/j6VatWbI1r5FiGcL7wIi9qRbwC5a22qZfp75EUeOhBcyQ4Ha
        cEeKNiBfzg3pjjBz20FXIVZGfevrtmDGdypN2qVW0Xdng4p1IacycAmB3aLHC+e9LLrlx/jul3KvOpC19AJkTpZ1+ImCxFLoKOdu
        5iEe1rzydQtinNW6XM6MgCsp6Ga634W3ZFY2ef4=
        """
    )
    private val cryptoKitShareBox = base64(
        """
        A1SDf9Mz3bb1DU/pKmMR1UaXJA9bTvZjM4TyA/hqCn2cimXX2Lyeh8W4bR9JEMVUat6JoIdDf7riagEbrfIZ/yedA16S+8xDwVWe
        1B1ViNAIH70fil1pNKjIkvMIMWSWbKHDgYyxfsi+psy1m7opanCurBGhaqFq0uRL5hhbEgYQb2A320hjBhuQ+lI/EWzltpM+M/7s
        +vB4JRxG1UZ+26VBJdy7+l/UpFIzJNuGQjYGD0/n4mtk5KKMHM14clk3gxvV0ASiYU58My3NK1oJhbV/JxydHVQisJmxncQ9eaVc
        FNSJEgOUr4+MFkr0k5Ie0TDPtPbzsUAsue+KdWwdA6dq6DPhR4WP2YMvvmdla5xRarHsRbF3JI/DIGtmHAC8bPIcahDyCq9k2sDv
        RIFnwhwRwqBwHYFwkrwwap6iTNv23GRKpeCamyj5/1hMGDfl4EDq8T4CD2jsGazS+FTZgwCowoTic5MPXtDphts4rT/WEbKcfqmt
        lAP7WHmMwAlQxrJhHubHSLmgCV09xXgmfyvl4AcSWpAteXHxk5NT1F/HhHWBAe+zUjg7FV60WphowNNQ0N7KXNSAXggRksBRHppu
        VdSgRzybI2vCE2SbQ9tMEieXOnwlqmijx9ot13Ticaly0sXkoiEo3pA2UHyZ/buDEwuUu/YuUzIDBJ078xxO2/JMuq+PwB5aRJLn
        V5W7lOzgk4fLihQDQab8Y9HEAAhRwbAtn7k2uBq5ZgAIMiQ8y+wgC0uDXDmtCrxR5/zdYdvMYPAC0NRsiUMZSeTY4fQg3rFRevUv
        AtXl+o7266XftTbN+hA8jtUKzGWsoeiyBuB81FWCsuFt8iduGE7KVCMmRjGG/lNaB6gFbycWbxg8RCc5T/lu9rGhH0aMJslMiLtF
        FKL4Iy1eaojETC0oltNxi9CtHqMZJFRvabfHvkQvHFe8RWChoBacBhqWIvbHo1wWW9uIslTgPl1S/B9Q9Qkc5IMV5cGFgWlUqTQE
        zVxvp/2Af00eSUDdqDQc/FTgoxmsNOw48cimY4vfEJHGsopEaTiLmfXa3Qp4656OYDufYbUlmwatX+44O6Uw+cg4Q8UTlOy2OMcI
        5WVm/QROAtMa1DCymDYZ8N4eVw5N/XznxsvQWAkLp3f9Kf1dwmCWxMyb06DIs1aPDpyIRjj161lF+Vv++JcktksAPeKq8eKhM5ze
        FEzTYUVA2sCq+aTTWHpe5JsRsFGLdGv5Dwm35J1UTXozI9Dx48ee2wWwFV5awGCSqwyMi9OHpwZSy2TntOagtoA29vgdpRSL+adU
        IFtUCUAZwBdh8f69ejSe1Ym9Xq1TCIwe9SUtl9pFS5eByyjxKrMMJBXY3gSV4tivIuLuP+J/TsuH2ZKQ3udq11mNDn9JA8ZHSOhz
        vQu63460Y4PSm/8K2IaWQLS7XsasDHmXzRlK0Y7QllOEaTI6CCbBw1KlfUGQekrBAWmh+Jo2TBx7YT2rpJhNlBu+LWu/UXWmVV7/
        knBGF/BALpKVG15cn1E73DiWDlcVl9z3AgywZGs+5A==
        """
    )
    private val cryptoKitLabelBox = base64(
        """
        A6hJzDnRil5jruGoQQdM64bWT8GLHq/9dh1+lGkWDKBpgvMFmg8kbWh+hTjrWKNiknw/RosBuahhBRzi7L6ODsQXfyM5GmZD3qeD
        Mj2k+OC+EaTWiwqv/EoRuviNbHoscuCWVizbPaele10Syb0APqZHeqUzGaNkyIWr9HQ22kxcckRqhpL4r3Y5u2BEcPpldFZadH+h
        uh6OZk5x7F2MWPN/3FOG2UimTaM4G8lauqWZ84QHXHakjELHjwrXRKJJdsJnCXoBXOSEPsFeU4dZSGqcwg1qMPXWRgZBEORi7yhA
        uAKxbU9zJ0LruD7IKxKsq4tLHBJHE887HSuezW+ECwyalTynAwLJQAvSbLr7ZxT+14OWqQRZTBimeQ/ew+PKVmW5nOjz39vA8Fsh
        whOPVr7nRYjp+m7KxEfwgLZlauzi4LO8nPa89bX4/uaD1/g2sRU1tGH9SeZF6xUVkp7+su873y0kPmKMMDDCTbbkv2zLHYF6WLvg
        skOvIRUYaB2cnCGoL/umwbcudZMHmi846eATbGbhpSUgEsoY6yRd47xn4iYWG5nMmsj/XcXDRVdN0YmCh9OH1NBbSw11dEbzugID
        mUjSNNgO75+BEeWdr1i45VjBeFf4AKSqzneapzFItdGjZIDTmuZoNPhTCb5SLomMIp7siRzGBGySxYG/Wo3MfPh/PeVmAtCL214Z
        xretzbeoVZRSiGU4eRHFe546MIYOUWghrX6JRJJniVOcGWLV+7LjKtd6L8FBIXsU6VzmXFh5sv9pMT0irB6napGLNvlvOus2Fhlr
        n34ZftSMHZx78octiXQNLn0u0ahCJ9QjgLnkJ+jy2dBW81Gf8TnOIH7g2KBXRG2WUirpIPV2OAL4nRpmOL/gKIt8WhfMNzGTTioF
        1qiMXGO8N4aZkneHgPV7MJwiuJfkms5tIsePGamz94dEcn88+kzZmc45zaKVOsz9DpAWvY26tNDSkQ4VvE6ryTgpcty9bA9Tl9N3
        wJP5ZLgZTYyltBTuIXw6b9/XsmROS2e4KzRetCTTgzPtWpayPzB3HtcYJ8kA4392tliRpW7ukonzSiHtnjkttUwGMq9Ifaq4TU3v
        Y5M4DHXfFMOwe9nTHvYGdqGH8y6ysFSXO0MASxwvjJo+f0FvU0+MNunvU6SHawlLowJOli6bruV5vH5CwcvFVOOtxXUcpok8Omdx
        3jcIOJe/X8hEIw6B6fsD9iYxXzVIT8oHNINGlaqyhsWK/c++OKYDJ6S2ec4Q7wVjprmRRoCsk7766DyAfszcB9+iKFgICA1gOmPu
        KOiiToP9ZNNvzeQ0D0ePsaj3/AMvu/9vIQJ5sFghMEbI9019W3kCmTbk4qKsH8W/iGwn/RcjxTcR26VWMgpfnDGi6bRgXvKOHF5W
        t0IATwpHupfxx3lMjdC9KlKXy6nt/HA6rpZ+uAzgrumVayyquLnqjyyO0yX4qbHSQ3h4AkDBBW/Pdu3/0ApW7LVLX0O15QLqV7fd
        HvnL4qsv6129RECv8aSeuOtONwFXM+mejOJ6x5o=
        """
    )

    // The MIME decoder skips the line breaks and the indentation.
    private fun base64(s: String): ByteArray = Base64.getMimeDecoder().decode(s)

    private fun vectorRecipient(): IdentityService {
        val recipient = newIdentity()
        val current = recipient.generateNewKeyPair()
        recipient.activateKeyPair(KeyPairMaterial(current.verifyKey, current.signKey, vectorRecipientEncKey, vectorRecipientDecKey))
        return recipient
    }

    @Test
    fun `the fixed recipient key derives the fixed public key`() {
        val digest = MessageDigest.getInstance("SHA-256").digest(vectorRecipientEncKey)
        assertEquals(vectorRecipientEncKeySha256, digest.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun `the BouncyCastle vector boxes open`() {
        val recipient = vectorRecipient()
        assertEquals("a share of a secret", String(recipient.decrypt(bouncyCastleShareBox), Charsets.UTF_8))
        assertEquals("Bitcoin seed \uD83D\uDD11", recipient.openLabel(bouncyCastleLabelBox))
    }

    @Test
    fun `the CryptoKit vector boxes open`() {
        val recipient = vectorRecipient()
        assertEquals("a share of a secret", String(recipient.decrypt(cryptoKitShareBox), Charsets.UTF_8))
        assertEquals("Bitcoin seed \uD83D\uDD11", recipient.openLabel(cryptoKitLabelBox))
    }
}
