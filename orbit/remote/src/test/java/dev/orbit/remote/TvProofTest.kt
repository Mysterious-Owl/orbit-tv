package dev.orbit.remote

import org.junit.Assert.*
import org.junit.Test

class TvProofTest {
    private val token = "ab".repeat(32)
    private val nonce = "0123456789abcdef"
    private val proof = "5a4bdb539e7e8b70bdb75180217488aca850f35d407f0e1e322d02bd1334ac67"   // the TV's PhoneAuthTest has the same one

    @Test fun rightTv() = assertTrue(TvProof.matches(token, nonce, "192.168.1.50", proof))

    @Test fun anythingElse() {
        assertFalse(TvProof.matches(token, nonce, "192.168.1.51", proof))              // passed on by another device
        assertFalse(TvProof.matches(token, "0123456789abcdee", "192.168.1.50", proof)) // an old answer
        assertFalse(TvProof.matches("cd".repeat(32), nonce, "192.168.1.50", proof))
        assertFalse(TvProof.matches(token, nonce, "192.168.1.50", ""))
        assertNotEquals(token, TvProof.key(token))
    }
}
