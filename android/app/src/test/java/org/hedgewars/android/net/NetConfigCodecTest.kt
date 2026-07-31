package org.hedgewars.android.net

import org.hedgewars.android.config.Scheme
import org.hedgewars.android.config.Team
import org.hedgewars.android.config.WeaponSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixed-vector tests for the network encodings.
 *
 * These layouts are positional and shared with the desktop frontend; getting
 * one wrong yields a room that looks right and a match that desyncs, so the
 * expectations here are transcribed from the C++ rather than from our own
 * output.
 */
class NetConfigCodecTest {

    private fun team(name: String) = Team(
        name = name,
        hogNames = (1..8).map { "$name$it" },
        grave = "Statue",
        fort = "Plane",
        voicepack = "Default",
        flag = "hedgewars",
        hat = "chef",
        difficulty = 2,
    )

    // ---------------------------------------------------------------- scheme

    @Test
    fun `scheme carries 45 fields`() {
        assertEquals(45, NetConfigCodec.schemeToNet(Scheme.DEFAULT).size)
    }

    /** Values from frontend-qt6/model/gameSchemeModel.cpp defaultScheme. */
    @Test
    fun `default scheme matches the desktop vector`() {
        val f = NetConfigCodec.schemeToNet(Scheme.DEFAULT)
        assertEquals("Default", f[0])
        assertEquals("false", f[1])    // switch hog
        assertEquals("true", f[12])    // random order
        assertEquals("false", f[25])   // bottom border
        assertEquals("100", f[26])     // damage modifier
        assertEquals("45", f[27])      // turn time
        assertEquals("100", f[28])     // init health
        assertEquals("15", f[29])      // sudden death
        assertEquals("5", f[30])       // case probability
        assertEquals("3", f[31])       // mines time
        assertEquals("4", f[32])       // mines number
        assertEquals("2", f[34])       // explosives
        assertEquals("35", f[37])      // health case probability
        assertEquals("25", f[38])      // health case amount
        assertEquals("47", f[39])      // water rise
        assertEquals("5", f[40])       // health decrease
        assertEquals("100", f[41])     // rope modifier
        assertEquals("100", f[42])     // get away time
        assertEquals("0", f[43])       // world edge
    }

    @Test
    fun `last scheme field is prefixed so an empty scriptparam keeps its slot`() {
        assertEquals("!", NetConfigCodec.schemeToNet(Scheme.DEFAULT)[44])
        val withParam = Scheme.DEFAULT.copy(scriptParam = "40")
        assertEquals("!40", NetConfigCodec.schemeToNet(withParam)[44])
    }

    @Test
    fun `scheme survives a round trip`() {
        val scheme = Scheme.DEFAULT.copy(
            name = "Pro Mode",
            switchHog = true,
            infiniteAttacks = true,
            turnTimeSec = 15,
            explosives = 0,
            worldEdge = 2,
            scriptParam = "7",
        )
        assertEquals(scheme, NetConfigCodec.schemeFromNet(NetConfigCodec.schemeToNet(scheme)))
    }

    @Test
    fun `a scheme of the wrong size is rejected rather than half-read`() {
        assertNull(NetConfigCodec.schemeFromNet(listOf("Default", "false")))
    }

    /**
     * Qt turns a string into a bool by rejecting only "false", "0" and the
     * empty string. A desktop room master relies on that, so we copy it.
     */
    @Test
    fun `booleans follow Qt string-to-bool rules`() {
        val fields = NetConfigCodec.schemeToNet(Scheme.DEFAULT).toMutableList()
        fields[1] = "true"; fields[2] = "1"; fields[3] = "yes"
        fields[4] = "false"; fields[5] = "0"; fields[6] = ""
        val scheme = NetConfigCodec.schemeFromNet(fields)!!
        assertTrue(scheme.switchHog)
        assertTrue(scheme.divideTeams)
        assertTrue(scheme.solidLand)
        assertFalse(scheme.border)
        assertFalse(scheme.lowGravity)
        assertFalse(scheme.laserSight)
    }

    // ------------------------------------------------------------------ ammo

    @Test
    fun `ammo is the name then the four strings joined`() {
        val fields = NetConfigCodec.ammoToNet(WeaponSet.DEFAULT)
        assertEquals(2, fields.size)
        assertEquals(WeaponSet.DEFAULT.name, fields[0])
        assertEquals(WeaponSet.SIZE * 4, fields[1].length)
        assertEquals(WeaponSet.DEFAULT, NetConfigCodec.ammoFromNet(fields))
    }

    @Test
    fun `an ammo string of another engine version is refused, not truncated`() {
        assertNull(NetConfigCodec.ammoFromNet(listOf("Short", "0123")))
        assertNull(NetConfigCodec.ammoFromNet(listOf("Odd", "x".repeat(WeaponSet.SIZE * 4))))
    }

    // ------------------------------------------------------------------ team

    @Test
    fun `outgoing team is name colour grave fort voicepack flag difficulty then 8 hogs`() {
        val fields = NetConfigCodec.addTeamToNet(team("Alpha"), colorIndex = 3)
        assertEquals(23, fields.size)
        assertEquals("Alpha", fields[0])
        assertEquals("3", fields[1])
        assertEquals("Statue", fields[2])
        assertEquals("Plane", fields[3])
        assertEquals("Default", fields[4])
        assertEquals("hedgewars", fields[5])
        assertEquals("2", fields[6])
        assertEquals("Alpha1", fields[7])
        assertEquals("Alpha8", fields[21])
    }

    /**
     * The "random fort" marker means something to this app and nothing to
     * anyone else: sent as-is, the other players look for a fort by that name
     * and the engine dies generating the map. Callers roll it first — this
     * pins the encoder's side of the contract.
     */
    @Test
    fun `no field of an outgoing team may be empty or a local marker`() {
        val fields = NetConfigCodec.addTeamToNet(team("Alpha"), colorIndex = 0)
        for (field in fields) {
            assertTrue("empty field in ADD_TEAM", field.isNotEmpty())
            assertFalse("local marker leaked: $field", field == Team.FORT_RANDOM)
        }
    }

    /** One hat per team here, one per hedgehog on the wire. */
    @Test
    fun `the team hat is repeated across all eight slots`() {
        val fields = NetConfigCodec.addTeamToNet(team("Alpha"), colorIndex = 0)
        for (i in 0 until 8) assertEquals("chef", fields[8 + i * 2])
    }

    /** The server swaps the colour out for the owner: a different layout. */
    @Test
    fun `incoming team puts the owner where the colour was sent`() {
        val wire = listOf(
            "Beta", "Grave2", "Fort2", "Voice2", "flag2", "someone", "4",
        ) + (1..8).flatMap { listOf("Beta$it", "hat$it") }
        val entry = NetConfigCodec.teamFromNet(wire, myNick = "me")!!
        assertEquals("Beta", entry.name)
        assertEquals("Grave2", entry.grave)
        assertEquals("Fort2", entry.fort)
        assertEquals("Voice2", entry.voicepack)
        assertEquals("flag2", entry.flag)
        assertEquals("someone", entry.owner)
        assertEquals(4, entry.difficulty)
        assertEquals("Beta1" to "hat1", entry.hogs[0])
        assertEquals("Beta8" to "hat8", entry.hogs[7])
        assertFalse(entry.local)
    }

    @Test
    fun `a team owned by us is marked local, which is what drives erdriven`() {
        val wire = listOf("Mine", "g", "f", "v", "fl", "me", "0") +
            (1..8).flatMap { listOf("h$it", "NoHat") }
        assertTrue(NetConfigCodec.teamFromNet(wire, myNick = "me")!!.local)
    }

    @Test
    fun `an empty hat is replaced, the engine cannot load it`() {
        val wire = listOf("T", "g", "f", "v", "fl", "o", "0") +
            (1..8).flatMap { listOf("h$it", "") }
        assertEquals("NoHat", NetConfigCodec.teamFromNet(wire, myNick = "me")!!.hogs[0].second)
    }

    @Test
    fun `a team message of the wrong size is rejected`() {
        assertNull(NetConfigCodec.teamFromNet(listOf("T", "g"), myNick = "me"))
    }

    // ------------------------------------------------------------------- map

    /** Key order of the room's map settings, gameServer/CoreTypes.hs. */
    @Test
    fun `full map config reads in key order`() {
        val setup = NetConfigCodec.applyFullMapConfig(
            NetGameSetup(),
            listOf("12", "Bamboo", "1", "3", "{seed}", "5"),
        )
        assertEquals(12, setup.featureSize)
        assertEquals("Bamboo", setup.map)
        assertEquals(1, setup.mapgen)
        assertEquals(3, setup.mazeSize)
        assertEquals("{seed}", setup.seed)
        assertEquals(5, setup.template)
    }

    @Test
    fun `hand-drawn maps are reported unsupported instead of starting the engine`() {
        assertFalse(NetGameSetup(mapgen = NetGameSetup.MAPGEN_DRAWN).supported)
        assertTrue(NetGameSetup(mapgen = 0).supported)
    }

    /**
     * A default room must be publishable as-is. An empty value would end the
     * CFG message early and leave the server misreading everything after it —
     * which is exactly what an empty seed and map once did.
     */
    @Test
    fun `default settings have nothing empty to publish`() {
        val setup = NetGameSetup()
        assertTrue(setup.seed.isNotEmpty())
        assertTrue(setup.map.isNotEmpty())
        assertTrue(setup.theme.isNotEmpty())
        assertTrue(setup.script.isNotEmpty())
        assertTrue(setup.scheme.name.isNotEmpty())
        assertTrue(setup.ammo.name.isNotEmpty())
        for (field in NetConfigCodec.schemeToNet(setup.scheme)) assertTrue(field.isNotEmpty())
        for (field in NetConfigCodec.ammoToNet(setup.ammo)) assertTrue(field.isNotEmpty())
    }
}
