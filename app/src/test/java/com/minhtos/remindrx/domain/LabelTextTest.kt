package com.minhtos.remindrx.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class LabelTextTest {
    @Test fun singlePhotoIsUnchanged() {
        assertEquals("METFORMIN 500 MG\nTake 1 tablet", LabelText.combine(listOf("METFORMIN 500 MG\nTake 1 tablet")))
    }

    @Test fun orderIsPreservedAndJoinedByNewline() {
        assertEquals("first\nsecond\nthird", LabelText.combine(listOf("first", "second", "third")))
    }

    @Test fun photosWithoutTextAreSkipped() {
        assertEquals("first\nthird", LabelText.combine(listOf("first", "  \n", "third")))
    }

    @Test fun noTextAnywhereIsEmpty() {
        assertEquals("", LabelText.combine(emptyList()))
        assertEquals("", LabelText.combine(listOf("", " ")))
    }
}
