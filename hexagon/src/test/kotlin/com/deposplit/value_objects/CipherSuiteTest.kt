package com.deposplit.value_objects

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CipherSuiteTest {

    @Test
    fun `wireValue round-trips through fromWire`() {
        for (suite in CipherSuite.entries) {
            assertEquals(suite, CipherSuite.fromWire(suite.wireValue))
        }
    }

    @Test
    fun `fromWire returns null for an unknown value`() {
        assertNull(CipherSuite.fromWire("made-up-suite"))
    }

    @Test
    fun `fromWire does not know the retired Curve25519 suite`() {
        assertNull(CipherSuite.fromWire("ed25519+x25519-v1"))
    }

    @Test
    fun `current is the mldsa65+xwing-v1 suite with the key lengths of ML-DSA-65 and X-Wing`() {
        assertEquals("mldsa65+xwing-v1", CipherSuite.current.wireValue)
        assertEquals(1952, CipherSuite.current.verifyKeyLength)
        assertEquals(1216, CipherSuite.current.encKeyLength)
    }
}
