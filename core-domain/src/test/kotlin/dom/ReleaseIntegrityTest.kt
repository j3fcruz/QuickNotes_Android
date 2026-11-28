package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.domain.ReleaseIntegrity.Comparison
import org.junit.Assert.*
import org.junit.Test

class ReleaseIntegrityTest {
    private val h = "d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab"

    @Test fun formatsRoundTrip() {
        assertEquals(h, ReleaseIntegrity.normalize(ReleaseIntegrity.grouped(h)))
        assertEquals(h, ReleaseIntegrity.normalize(ReleaseIntegrity.colonUpper(h)))
        assertEquals(8, ReleaseIntegrity.grouped(h).split(' ').size); assertTrue(ReleaseIntegrity.grouped(h).split(' ').all { it.length == 8 })
        assertEquals(32, ReleaseIntegrity.colonUpper(h).split(':').size); assertEquals(ReleaseIntegrity.colonUpper(h), ReleaseIntegrity.colonUpper(h).uppercase())
    }

    @Test fun acceptsEveryCommonPasteFormat() {
        for (p in listOf(h, h.uppercase(), "  $h\n", "sha256:$h", ReleaseIntegrity.grouped(h), ReleaseIntegrity.colonUpper(h), "SHA256: " + ReleaseIntegrity.colonUpper(h)))
            assertEquals(p, Comparison.MATCH, ReleaseIntegrity.compare(p, h))
    }

    @Test fun mismatchAndInvalidAreDistinguished() {
        val flipped = h.dropLast(1) + (if (h.last() == '0') '1' else '0')
        assertEquals(Comparison.MISMATCH, ReleaseIntegrity.compare(flipped, h))
        assertEquals(Comparison.MISMATCH, ReleaseIntegrity.compare(h, null))              // nothing computed -> never a match
        assertEquals(Comparison.EMPTY, ReleaseIntegrity.compare("   ", h))
        assertEquals(Comparison.INVALID_FORMAT, ReleaseIntegrity.compare(h.dropLast(1), h))   // 63 chars
        assertEquals(Comparison.INVALID_FORMAT, ReleaseIntegrity.compare(h + "0", h))         // 65 chars
        assertEquals(Comparison.INVALID_FORMAT, ReleaseIntegrity.compare("z" + h.drop(1), h)) // non-hex
        assertFalse(ReleaseIntegrity.isSha256("")); assertTrue(ReleaseIntegrity.isSha256(h))
    }
}
