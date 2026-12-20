package org.hedgewars.android.net

import org.hedgewars.android.config.Scheme
import org.hedgewars.android.config.Team
import org.hedgewars.android.config.WeaponSet

/**
 * Translates game settings to and from the network protocol.
 *
 * Every layout here is positional and shared with the desktop frontend, so the
 * field orders below are transcribed from it rather than invented:
 *
 *  - scheme: 45 fields, frontend-qt6/model/gameSchemeModel.cpp defaultScheme
 *  - team: 23 fields, and the outgoing and incoming layouts DIFFER (the server
 *    replaces the colour with the owner) — newnetclient.cpp AddTeam vs
 *    team.cpp HWTeam(const QStringList&)
 *  - map: FULLMAPCONFIG is the room's map settings in key order,
 *    gameServer/CoreTypes.hs
 *
 * A mismatch here does not fail loudly: it produces a room that looks fine and
 * a match that desyncs. Hence the unit tests with fixed vectors.
 */
object NetConfigCodec {

    /** Hedgehogs per team in the protocol — always 8 slots, even if fewer play. */
    private const val MAX_TEAM_NAME = 40
    const val HOGS_PER_TEAM = Team.MAX_HOGS

    private const val SCHEME_FIELDS = 45

    // ---------------------------------------------------------------- scheme

    /**
     * SCHEME payload, 45 fields.
     *
     * Booleans go out as "true"/"false" (Qt's QVariant(bool).toString()), and
     * the last field is prefixed with '!' — the desktop does that so an empty
     * scriptparam still occupies its slot.
     */
    fun schemeToNet(scheme: Scheme): List<String> = with(scheme) {
        listOf(
            name,
            b(switchHog), b(divideTeams), b(solidLand), b(border), b(lowGravity),
            b(laserSight), b(invulnerable), b(resetHealth), b(vampirism), b(karma),
            b(artillery), b(randomOrder), b(king), b(placeHogs), b(sharedAmmo),
            b(disableGirders), b(disableLandObjects), b(aiSurvival), b(infiniteAttacks),
            b(resetWeapons), b(perHogAmmo), b(noWind), b(moreWind), b(tagTeam),
            b(bottomBorder),
            damagePercent.toString(), turnTimeSec.toString(), initHealth.toString(),
            suddenDeathTurns.toString(), caseFreq.toString(), minesTimeSec.toString(),
            minesNum.toString(), mineDudPercent.toString(), explosives.toString(),
            airMines.toString(), sentries.toString(), healthCaseProb.toString(),
            healthCaseAmount.toString(), waterRise.toString(), healthDecrease.toString(),
            ropePercent.toString(), getAwayTime.toString(), worldEdge.toString(),
            "!$scriptParam",
        )
    }

    /** Parses a received SCHEME payload; null when it is not 45 fields. */
    fun schemeFromNet(fields: List<String>): Scheme? {
        if (fields.size != SCHEME_FIELDS) return null
        return Scheme(
            name = fields[0],
            switchHog = pb(fields[1]), divideTeams = pb(fields[2]), solidLand = pb(fields[3]),
            border = pb(fields[4]), lowGravity = pb(fields[5]), laserSight = pb(fields[6]),
            invulnerable = pb(fields[7]), resetHealth = pb(fields[8]), vampirism = pb(fields[9]),
            karma = pb(fields[10]), artillery = pb(fields[11]), randomOrder = pb(fields[12]),
            king = pb(fields[13]), placeHogs = pb(fields[14]), sharedAmmo = pb(fields[15]),
            disableGirders = pb(fields[16]), disableLandObjects = pb(fields[17]),
            aiSurvival = pb(fields[18]), infiniteAttacks = pb(fields[19]),
            resetWeapons = pb(fields[20]), perHogAmmo = pb(fields[21]), noWind = pb(fields[22]),
            moreWind = pb(fields[23]), tagTeam = pb(fields[24]), bottomBorder = pb(fields[25]),
            damagePercent = pi(fields[26], 100), turnTimeSec = pi(fields[27], 45),
            initHealth = pi(fields[28], 100), suddenDeathTurns = pi(fields[29], 15),
            caseFreq = pi(fields[30], 5), minesTimeSec = pi(fields[31], 3),
            minesNum = pi(fields[32], 4), mineDudPercent = pi(fields[33], 0),
            explosives = pi(fields[34], 2), airMines = pi(fields[35], 0),
            sentries = pi(fields[36], 0), healthCaseProb = pi(fields[37], 35),
            healthCaseAmount = pi(fields[38], 25), waterRise = pi(fields[39], 47),
            healthDecrease = pi(fields[40], 5), ropePercent = pi(fields[41], 100),
            getAwayTime = pi(fields[42], 100), worldEdge = pi(fields[43], 0),
            scriptParam = fields[44].removePrefix("!"),
        )
    }

    // ------------------------------------------------------------------ ammo

    /** AMMO payload: the set's name, then its four digit strings joined. */
    fun ammoToNet(set: WeaponSet): List<String> =
        listOf(set.name, set.loadout + set.probability + set.delay + set.crate)

    /**
     * Splits a received AMMO payload back into a weapon set. Returns null when
     * the string is not four equal-length digit runs — a set built for another
     * engine version, which we must not silently truncate.
     */
    fun ammoFromNet(fields: List<String>): WeaponSet? {
        if (fields.size < 2) return null
        val all = fields[1]
        val n = WeaponSet.SIZE
        if (all.length != n * 4 || !all.all { it in '0'..'9' }) return null
        return WeaponSet(
            name = fields[0],
            loadout = all.substring(0, n),
            probability = all.substring(n, 2 * n),
            delay = all.substring(2 * n, 3 * n),
            crate = all.substring(3 * n, 4 * n),
        )
    }

    // ------------------------------------------------------------------ team

    /**
     * [name], or a variant of it that is not in [taken]: first with the
     * player's [nick], then with a number. Kept to the length and characters
     * the server accepts in names.
     */
    fun freeTeamName(name: String, nick: String, taken: Collection<String>): String {
        fun free(s: String) = taken.none { it.equals(s, ignoreCase = true) }
        if (free(name)) return name
        val suffixes = sequenceOf(" - ${nick.take(16)}") +
            generateSequence(2) { it + 1 }.map { " $it" }
        return suffixes
            .map { name.take(MAX_TEAM_NAME - it.length).trimEnd() + it }
            .first(::free)
    }

    /**
     * ADD_TEAM payload we send, 23 fields: name, colour, grave, fort,
     * voicepack, flag, difficulty, then 8 × (hog name, hat).
     *
     * The team carries a single hat, so it is repeated across the eight slots.
     * The fort must already be resolved: "*" means "pick one at random" to us
     * and nothing at all to anyone else.
     */
    fun addTeamToNet(team: Team, colorIndex: Int): List<String> {
        val hat = team.hat.ifEmpty { "NoHat" }
        return buildList {
            add(team.name)
            add(colorIndex.toString())
            add(team.grave)
            add(team.fort)
            add(team.voicepack)
            add(team.flag)
            add(team.difficulty.toString())
            for (i in 0 until HOGS_PER_TEAM) {
                add(team.hogNames.getOrElse(i) { "Hedgehog ${i + 1}" })
                add(hat)
            }
        }
    }

    /**
     * ADD_TEAM as the server sends it, 23 fields: name, grave, fort,
     * voicepack, flag, OWNER, difficulty, then 8 × (hog name, hat).
     *
     * Note the layout differs from what we send: the server drops the colour
     * (it announces it separately in TEAM_COLOR) and inserts the owner.
     */
    fun teamFromNet(fields: List<String>, myNick: String): NetTeamEntry? {
        if (fields.size != 7 + HOGS_PER_TEAM * 2) return null
        val hogs = (0 until HOGS_PER_TEAM).map { i ->
            // The desktop guards against empty hats here, having seen them in
            // the wild; the engine would fail to load the texture.
            fields[7 + i * 2] to fields[8 + i * 2].ifEmpty { "NoHat" }
        }
        val owner = fields[5]
        return NetTeamEntry(
            name = fields[0],
            grave = fields[1],
            fort = fields[2],
            voicepack = fields[3],
            flag = fields[4],
            owner = owner,
            difficulty = fields[6].toIntOrNull() ?: 0,
            hogs = hogs,
            local = owner == myNick,
        )
    }

    // ------------------------------------------------------------------- map

    /**
     * Applies FULLMAPCONFIG, which the server sends as the room's map settings
     * in key order: FEATURE_SIZE, MAP, MAPGEN, MAZE_SIZE, SEED, TEMPLATE.
     */
    fun applyFullMapConfig(setup: NetGameSetup, fields: List<String>): NetGameSetup {
        if (fields.size < 6) return setup
        return setup.copy(
            featureSize = fields[0].toIntOrNull() ?: setup.featureSize,
            map = fields[1],
            mapgen = fields[2].toIntOrNull() ?: setup.mapgen,
            mazeSize = fields[3].toIntOrNull() ?: setup.mazeSize,
            seed = fields[4],
            template = fields[5].toIntOrNull() ?: setup.template,
        )
    }

    // -------------------------------------------------------------- internal

    private fun b(v: Boolean) = if (v) "true" else "false"

    /**
     * Qt's QVariant(QString).toBool(): everything is true except "false", "0"
     * and the empty string. Copied deliberately — a stricter reading would
     * disagree with a desktop room master.
     */
    private fun pb(s: String) = !(s.isEmpty() || s == "0" || s.equals("false", ignoreCase = true))

    private fun pi(s: String, fallback: Int) = s.toIntOrNull() ?: fallback
}
