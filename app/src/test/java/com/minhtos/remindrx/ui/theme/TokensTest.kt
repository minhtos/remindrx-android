package com.minhtos.remindrx.ui.theme

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scaffold smoke test: proves the JVM unit-test stage runs, and pins the shared design tokens. */
class TokensTest {
    @Test
    fun primaryMatchesIosBrandColour() {
        assertEquals(0xFF0066CC.toInt(), Tokens.Primary.toArgb())
    }

    @Test
    fun touchTargetMeetsMaterialMinimum() {
        assertTrue(Tokens.MinTouchTarget >= 48.dp)
    }
}
