package org.hedgewars.android.net

import org.hedgewars.android.config.ConfigSerializer
import org.hedgewars.android.config.Scheme
import org.hedgewars.android.config.Team
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The engine command stream of a network match.
 *
 * Every player builds this from the same room settings, so it must contain
 * nothing local — and it must mark exactly the right teams as driven from the
 * network. Both mistakes produce a match that starts fine and diverges.
 */
class NetGameConfigTest {

    private fun entry(name: String, owner: String, local: Boolean, color: Int = 0) =
        NetTeamEntry(
            name = name,
            grave = "Statue",
            fort = "Plane",
            voicepack = "Default",
            flag = "hedgewars",
            owner = owner,
            difficulty = 0,
            hogs = (1..8).map { "$name$it" to "NoHat" },
            local = local,
            colorIndex = color,
            hogCount = 3,
        )

    private fun setup() = NetGameSetup(
        scheme = Scheme.DEFAULT.copy(turnTimeSec = 30, initHealth = 120),
        seed = "{fixed}",
        theme = "Bamboo",
        map = "+rnd+",
    )

    @Test
    fun `a network game announces itself as one`() {
        assertEquals("TN", ConfigSerializer.netGame(setup(), emptyList()).first())
    }

    /** Only the teams this device owns take orders from this device. */
    @Test
    fun `teams we do not own are marked as driven from the network`() {
        val cmds = ConfigSerializer.netGame(
            setup(),
            listOf(entry("Mine", "me", local = true), entry("Theirs", "you", local = false)),
        )
        val mine = cmds.indexOfFirst { it.startsWith("eaddteam") && it.endsWith("Mine") }
        val theirs = cmds.indexOfFirst { it.startsWith("eaddteam") && it.endsWith("Theirs") }
        assertFalse("our own team must not be external", cmds[mine + 1] == "erdriven")
        assertEquals("erdriven", cmds[theirs + 1])
        assertEquals(1, cmds.count { it == "erdriven" })
    }

    /** The hash identifies the owner, so both sides agree on who plays what. */
    @Test
    fun `a team is identified by its owner, not by this device`() {
        val cmds = ConfigSerializer.netGame(setup(), listOf(entry("T", "someone", local = false)))
        val add = cmds.first { it.startsWith("eaddteam") }
        assertTrue(add.contains(ConfigSerializer.md5Hex("someone")))
        assertTrue(cmds.contains("eowner someone"))
    }

    @Test
    fun `only the hedgehogs the server allotted are added`() {
        val cmds = ConfigSerializer.netGame(setup(), listOf(entry("T", "me", local = true)))
        assertEquals(3, cmds.count { it.startsWith("eaddhh") })
        assertTrue(cmds.contains("eaddhh 0 120 T1"))
    }

    @Test
    fun `the room settings are what reaches the engine`() {
        val cmds = ConfigSerializer.netGame(setup(), emptyList())
        assertTrue(cmds.contains("etheme Bamboo"))
        assertTrue(cmds.contains("eseed {fixed}"))
        assertTrue(cmds.contains("e\$turntime 30000"))
        assertTrue(cmds.contains("e\$inithealth 120"))
    }

    /** Generated terrain has no map name; sending one would look for a file. */
    @Test
    fun `a generator token is not sent as a map name`() {
        assertFalse(ConfigSerializer.netGame(setup(), emptyList()).any { it.startsWith("emap") })
        val named = ConfigSerializer.netGame(setup().copy(map = "Bamboo"), emptyList())
        assertTrue(named.contains("emap Bamboo"))
    }

    @Test
    fun `maze size only goes out for the generators that use it`() {
        val plain = ConfigSerializer.netGame(setup(), emptyList())
        assertFalse(plain.any { it.startsWith("e\$maze_size") })
        val maze = ConfigSerializer.netGame(setup().copy(mapgen = 1, mazeSize = 3), emptyList())
        assertTrue(maze.contains("e\$maze_size 3"))
    }

    /**
     * The "random fort" marker never reaches the engine either: it would look
     * for a fort by that name and die while generating a forts map.
     */
    @Test
    fun `an unresolved fort is replaced rather than passed on`() {
        val cmds = ConfigSerializer.netGame(
            setup(),
            listOf(entry("T", "me", local = true).copy(fort = Team.FORT_RANDOM)),
        )
        assertFalse(cmds.contains("efort ${Team.FORT_RANDOM}"))
        assertTrue(cmds.any { it.startsWith("efort ") })
    }
}
