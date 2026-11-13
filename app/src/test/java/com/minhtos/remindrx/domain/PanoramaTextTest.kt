package com.minhtos.remindrx.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class PanoramaTextTest {
    @Test fun dropsSeamLinesRepeatedFromPreviousTile() {
        val merged = PanoramaText.merge(listOf("DOXYCYCLINE 100 MG\nTAKE 1 CAPSULE", "Take 1 capsule.\nTWICE DAILY WITH FOOD"))
        assertEquals("DOXYCYCLINE 100 MG\nTAKE 1 CAPSULE\nTWICE DAILY WITH FOOD", merged)
    }

    @Test fun keepsRepeatedLinesThatAreNotAtASeam() {
        assertEquals("A\nB\nA", PanoramaText.merge(listOf("A\nB\nA")))
    }

    @Test fun singleTileIsReturnedTrimmed() {
        assertEquals("ONE\nTWO", PanoramaText.merge(listOf("  ONE \n\n TWO ")))
    }
}
