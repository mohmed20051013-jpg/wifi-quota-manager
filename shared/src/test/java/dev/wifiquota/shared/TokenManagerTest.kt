package dev.wifiquota.shared

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test
import dev.wifiquota.shared.TokenManager.Action
import dev.wifiquota.shared.TokenManager.Error
import dev.wifiquota.shared.TokenManager.Result
import dev.wifiquota.shared.TokenManager.Unit

class TokenManagerTest {
    private val pair = TokenManager.newPairing()
    private fun code(counter: Long = 3) = TokenManager.generate(pair.secret, pair.deviceId, Action.ADD, "1.5", Unit.GB, counter)
    @Test fun validCode() {
        assertEquals(Result.Valid(TokenManager.Command(pair.deviceId, Action.ADD, 1536, 3)), TokenManager.verify(code(), pair.secret, pair.deviceId, 2))
    }
    @Test fun wrongDevice() {
        assertEquals(Result.Rejected(Error.WRONG_DEVICE), TokenManager.verify(code(), pair.secret, "0".repeat(32), 0))
    }
    @Test fun rejectsReusedAndOlderCounters() {
        for (last in listOf(3L, 4L)) assertEquals(Result.Rejected(Error.REUSED_COUNTER), TokenManager.verify(code(), pair.secret, pair.deviceId, last))
    }
    @Test fun rejectsTamperedAmount() {
        val parts = code().split('.').toMutableList()
        val bytes = Base64.getUrlDecoder().decode(parts[1])
        bytes[41] = 1
        parts[1] = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertEquals(Result.Rejected(Error.BAD_SIGNATURE), TokenManager.verify(parts.joinToString("."), pair.secret, pair.deviceId, 0))
    }
    @Test fun mbAndGbRounding() {
        assertEquals(100, TokenManager.toMegabytes("100.49", Unit.MB))
        assertEquals(101, TokenManager.toMegabytes("١٠٠٫٥", Unit.MB))
        assertEquals(102, TokenManager.toMegabytes("0.1", Unit.GB))
        assertEquals(103, TokenManager.toMegabytes("0.1002", Unit.GB))
        assertTrue(runCatching { TokenManager.toMegabytes("0.1", Unit.MB) }.isFailure)
        assertTrue(runCatching { TokenManager.toMegabytes("-200", Unit.GB) }.isFailure)
    }
    @Test fun roundTripsPairingAndRelease() {
        val parsed = TokenManager.importPairing(TokenManager.exportPairing(pair))!!
        assertEquals(pair.deviceId, parsed.deviceId)
        assertArrayEquals(pair.secret, parsed.secret)
        val release = TokenManager.generate(pair.secret, pair.deviceId, Action.RELEASE, "", Unit.MB, 8)
        assertEquals(Result.Valid(TokenManager.Command(pair.deviceId, Action.RELEASE, 0, 8)), TokenManager.verify(release, pair.secret, pair.deviceId, 7))
    }

    @Test fun pauseCodeCarriesMinutesAndStaysDistinct() {
        val pause = TokenManager.pause(pair.secret, pair.deviceId, 120, 5)
        assertEquals(Result.Valid(TokenManager.Command(pair.deviceId, TokenManager.Action.PAUSE, 120, 5)),
            TokenManager.verify(pause, pair.secret, pair.deviceId, 4))
        assertTrue(runCatching { TokenManager.pause(pair.secret, pair.deviceId, 0, 6) }.isFailure)
        assertTrue(runCatching { TokenManager.pause(pair.secret, pair.deviceId, TokenManager.MAX_PAUSE_MINUTES + 1, 7) }.isFailure)
    }
}
