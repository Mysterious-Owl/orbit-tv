package dev.orbit.remote

import dev.orbit.shared.Proof
import org.junit.Assert.*
import org.junit.Test

class TvProofTest {
    private val token = "ab".repeat(32)

    /** Fixed, so that a later version of one app still understands the other. */
    @Test fun neverChanges() {
        assertEquals("5a4bdb539e7e8b70bdb75180217488aca850f35d407f0e1e322d02bd1334ac67", Proof.sign(Proof.key(token), "0123456789abcdef", "192.168.1.50"))
        assertNotEquals(token, Proof.key(token))
        assertTrue(Proof.same("a", "a")); assertFalse(Proof.same("a", "b"))
    }
}
