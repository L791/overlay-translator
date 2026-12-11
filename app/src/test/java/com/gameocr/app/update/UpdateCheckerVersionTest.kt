package com.gameocr.app.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerVersionTest {
    @Test
    fun sameUpstreamReleaseDoesNotReplaceThaiBuild() {
        assertFalse(isNewerUpstreamRelease("0.4.8", "0.4.8-thai.2"))
        assertFalse(isNewerUpstreamRelease("0.4.7", "0.4.8-thai.2"))
        assertTrue(isNewerUpstreamRelease("0.4.9", "0.4.8-thai.2"))
    }

    @Test
    fun comparesNumericPartsAndRejectsInvalidVersions() {
        assertTrue(isNewerUpstreamRelease("0.4.10", "0.4.9"))
        assertFalse(isNewerUpstreamRelease("0.4.8.0", "0.4.8+local.2"))
        assertFalse(isNewerUpstreamRelease("latest", "0.4.8-thai.2"))
    }
}
