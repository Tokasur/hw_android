package org.hedgewars.android.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeTeamNameTest {
    private fun free(name: String, vararg taken: String) =
        NetConfigCodec.freeTeamName(name, "Darryl", taken.asList())

    @Test
    fun `a free name is kept`() = assertEquals("Hedgehogs", free("Hedgehogs", "Robots"))

    @Test
    fun `a taken name gets the player's nick, then a number`() {
        assertEquals("Hedgehogs - Darryl", free("Hedgehogs", "Hedgehogs"))
        assertEquals("Hedgehogs - Darryl", free("Hedgehogs", "hedgehogs"))
        assertEquals("Hedgehogs 2", free("Hedgehogs", "Hedgehogs", "Hedgehogs - Darryl"))
    }

    @Test
    fun `long names stay within the limit`() {
        val long = "x".repeat(40)
        val name = free(long, long)
        assertTrue(name, name.length <= 40 && name.endsWith(" - Darryl"))
    }
}
