package dev.wifiquota.shared

import org.junit.Assert.*
import org.junit.Test

class RecoveryCodeTest {
    @Test fun formatIsGroupedAndFixed() {
        val code = RecoveryCode.generate()
        assertEquals(23, code.length)
        assertEquals(3, code.count { it == '-' })
        assertTrue(code.split('-').all { it.length == 5 })
        assertTrue(RecoveryCode.valid(code))
    }

    @Test fun generatedCodesDiffer() {
        val codes = List(50) { RecoveryCode.generate() }.toSet()
        assertEquals(50, codes.size)
    }

    @Test fun hashesMatchOnlyTheSameCode() {
        val code = RecoveryCode.generate()
        val salt = RecoveryCode.newSalt()
        val expected = RecoveryCode.hash(code, salt)
        assertTrue(RecoveryCode.matches(code, salt, expected))
        assertTrue(RecoveryCode.matches(code.lowercase(), salt, expected))
        assertFalse(RecoveryCode.matches(RecoveryCode.generate(), salt, expected))
        assertFalse(RecoveryCode.matches(code, RecoveryCode.newSalt(), expected))
    }

    @Test fun normalizesLookalikesAndRejectsShortInput() {
        assertEquals("012131456789", RecoveryCode.normalize("O-1 2l3i4-5678 9"))
        assertFalse(RecoveryCode.valid("ABCDE"))
        assertFalse(RecoveryCode.matches("ABCDE", RecoveryCode.newSalt(), RecoveryCode.hash(RecoveryCode.generate(), ByteArray(16))))
    }
}
