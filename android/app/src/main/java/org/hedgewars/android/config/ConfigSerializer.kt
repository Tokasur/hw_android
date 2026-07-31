package org.hedgewars.android.config

import org.hedgewars.android.net.NetGameSetup
import org.hedgewars.android.net.NetTeamEntry
import java.security.MessageDigest

/**
 * Serializes a game setup into the engine's IPC command stream.
 *
 * Reference implementations: QTfrontend/game.cpp (commonConfig,
 * SendTrainingConfig), QTfrontend/ui/widget/gamecfgwidget.cpp (getFullConfig)
 * and QTfrontend/team.cpp (teamGameConfig). Order matters: game type token
 * first, then map/scheme, then per-team ammo + team definition.
 */
object ConfigSerializer {

    const val PLAYER_NAME = "Player"

    /** Generator ids as the room exchanges them (net/hwmap.h MapGenerator). */
    private const val MAPGEN_MAZE = 1
    private const val MAPGEN_PERLIN = 2

    /** Local game (TL): quick game vs CPU or hotseat multiplayer. */
    fun localGame(cfg: GameConfig): List<String> {
        val cmds = mutableListOf("TL")

        // --- map / rules (getFullConfig) ---
        cfg.script?.let { cmds += "escript $it" }
        when (val map = cfg.map) {
            is MapChoice.Named -> cmds += "emap ${map.mapName}"
            is MapChoice.Generated -> Unit
        }
        cmds += "etheme ${cfg.theme}"
        cmds += "eseed ${cfg.seed}"
        val s = cfg.scheme
        cmds += "e\$gmflags ${s.gameFlags()}"
        cmds += "e\$damagepct ${s.damagePercent}"
        cmds += "e\$turntime ${s.turnTimeSec * 1000}"
        cmds += "e\$inithealth ${s.initHealth}"
        cmds += "e\$sd_turns ${s.suddenDeathTurns}"
        cmds += "e\$casefreq ${s.caseFreq}"
        cmds += "e\$minestime ${s.minesTimeSec * 1000}"
        cmds += "e\$minesnum ${s.minesNum}"
        cmds += "e\$minedudpct ${s.mineDudPercent}"
        cmds += "e\$explosives ${s.explosives}"
        cmds += "e\$airmines ${s.airMines}"
        cmds += "e\$sentries ${s.sentries}"
        cmds += "e\$healthprob ${s.healthCaseProb}"
        cmds += "e\$hcaseamount ${s.healthCaseAmount}"
        cmds += "e\$waterrise ${s.waterRise}"
        cmds += "e\$healthdec ${s.healthDecrease}"
        cmds += "e\$ropepct ${s.ropePercent}"
        cmds += "e\$getawaytime ${s.getAwayTime}"
        cmds += "e\$worldedge ${s.worldEdge}"
        when (val map = cfg.map) {
            is MapChoice.Generated -> {
                cmds += "e\$template_filter ${map.templateFilter}"
                cmds += "e\$feature_size ${map.featureSize}"
                cmds += "e\$mapgen ${map.mapGen.id}"
                if (map.mapGen == MapGen.MAZE || map.mapGen == MapGen.PERLIN)
                    cmds += "e\$maze_size ${map.mazeSize}"
            }
            is MapChoice.Named -> {
                cmds += "e\$template_filter 0"
                cmds += "e\$feature_size 50"
                cmds += "e\$mapgen 0"
            }
        }
        cmds += "e\$scriptparam ${s.scriptParam}"

        // --- per team: ammo then team definition (commonConfig) ---
        val w = cfg.weapons
        for (slot in cfg.teams) {
            cmds += "eammloadt ${w.loadout}"
            cmds += "eammprob ${w.probability}"
            cmds += "eammdelay ${w.delay}"
            cmds += "eammreinf ${w.crate}"
            // ammo stores: one per team unless shared-ammo (then per clan);
            // Qt sends eammstore when sharedAmmo || !perHogAmmo
            if (s.sharedAmmo || !s.perHogAmmo) cmds += "eammstore"
            cmds += teamCommands(slot, s.initHealth)
        }
        return cmds
    }

    /**
     * Network game (TN): the room's settings, not this device's.
     *
     * Every player builds this same stream from what the room master
     * published, so it must depend on nothing local. The one thing that
     * differs per device is which teams it drives: ours run from our input,
     * the others replay commands coming off the network (erdriven).
     *
     * @param scriptPath the room's game style resolved to a script path, or
     *   null for a plain match.
     */
    fun netGame(
        setup: NetGameSetup,
        teams: List<NetTeamEntry>,
        scriptPath: String? = null,
    ): List<String> {
        val cmds = mutableListOf("TN")
        val s = setup.scheme

        // --- map / rules, in the desktop's order (getFullConfig) ---
        scriptPath?.let { cmds += "escript $it" }
        if (setup.isNamedMap) cmds += "emap ${setup.map}"
        cmds += "etheme ${setup.theme}"
        cmds += "eseed ${setup.seed}"
        cmds += "e\$gmflags ${s.gameFlags()}"
        cmds += "e\$damagepct ${s.damagePercent}"
        cmds += "e\$turntime ${s.turnTimeSec * 1000}"
        cmds += "e\$inithealth ${s.initHealth}"
        cmds += "e\$sd_turns ${s.suddenDeathTurns}"
        cmds += "e\$casefreq ${s.caseFreq}"
        cmds += "e\$minestime ${s.minesTimeSec * 1000}"
        cmds += "e\$minesnum ${s.minesNum}"
        cmds += "e\$minedudpct ${s.mineDudPercent}"
        cmds += "e\$explosives ${s.explosives}"
        cmds += "e\$airmines ${s.airMines}"
        cmds += "e\$sentries ${s.sentries}"
        cmds += "e\$healthprob ${s.healthCaseProb}"
        cmds += "e\$hcaseamount ${s.healthCaseAmount}"
        cmds += "e\$waterrise ${s.waterRise}"
        cmds += "e\$healthdec ${s.healthDecrease}"
        cmds += "e\$ropepct ${s.ropePercent}"
        cmds += "e\$getawaytime ${s.getAwayTime}"
        cmds += "e\$worldedge ${s.worldEdge}"
        cmds += "e\$template_filter ${setup.template}"
        cmds += "e\$feature_size ${setup.featureSize}"
        cmds += "e\$mapgen ${setup.mapgen}"
        cmds += "e\$scriptparam ${s.scriptParam}"
        if (setup.mapgen == MAPGEN_MAZE || setup.mapgen == MAPGEN_PERLIN) {
            cmds += "e\$maze_size ${setup.mazeSize}"
        }

        // --- per team: ammo then team definition (commonConfig) ---
        val w = setup.ammo
        for (team in teams) {
            cmds += "eammloadt ${w.loadout}"
            cmds += "eammprob ${w.probability}"
            cmds += "eammdelay ${w.delay}"
            cmds += "eammreinf ${w.crate}"
            if (s.sharedAmmo || !s.perHogAmmo) cmds += "eammstore"
            cmds += netTeamCommands(team, s.initHealth)
        }
        return cmds
    }

    /**
     * One team in a network game (team.cpp teamGameConfig, net branch).
     *
     * The hash identifies the owner, and [NetTeamEntry.local] decides whether
     * the engine takes orders from this device or from the network — get that
     * backwards and the match desynchronizes on the first turn.
     */
    fun netTeamCommands(team: NetTeamEntry, initHealth: Int): List<String> {
        val color = Team.COLORS[team.colorIndex % Team.COLORS.size]
        val cmds = mutableListOf<String>()
        cmds += "eaddteam ${md5Hex(team.owner)} $color ${team.name}"
        if (!team.local) cmds += "erdriven"
        cmds += "egrave ${team.grave}"
        cmds += "efort ${engineFort(team.fort)}"
        cmds += "evoicepack ${team.voicepack}"
        cmds += "eflag ${team.flag}"
        cmds += "eowner ${team.owner}"
        for (i in 0 until team.hogCount) {
            val (name, hat) = team.hogs[i]
            cmds += "eaddhh ${team.difficulty} $initHealth $name"
            cmds += "ehat $hat"
        }
        return cmds
    }

    /** Mission / training / campaign game (SendTrainingConfig). */
    fun missionGame(cfg: MissionConfig): List<String> {
        val cmds = mutableListOf("TL")
        cmds += missionTeamCommands(cfg.team)
        // Defensive default: the engine requires a theme before it can start
        // (cifTheme init flag) and normally the mission's Lua script sets one
        // in onGameInit — but if the script fails to, the engine dies with
        // "Some parameters not set". A script-provided theme still wins.
        cmds += "etheme Nature"
        cmds += "eseed ${GameConfig.newSeed()}"
        cmds += "escript ${cfg.script}"
        return cmds
    }

    /** Commands defining one team (team.cpp teamGameConfig). */
    fun teamCommands(slot: TeamSlot, initHealth: Int): List<String> {
        val t = slot.team
        val color = Team.COLORS[slot.colorIndex % Team.COLORS.size]
        val cmds = mutableListOf<String>()
        cmds += "eaddteam ${md5Hex(PLAYER_NAME)} $color ${t.name}"
        cmds += "egrave ${t.grave}"
        cmds += "efort ${engineFort(t.fort)}"
        cmds += "evoicepack ${t.voicepack}"
        cmds += "eflag ${t.flag}"
        for (i in 0 until slot.hogCount) {
            cmds += "eaddhh ${t.difficulty} $initHealth ${t.hogNames[i]}"
            cmds += "ehat ${t.hat}"
        }
        return cmds
    }

    private fun missionTeamCommands(t: Team): List<String> {
        val color = Team.COLORS[0]
        val cmds = mutableListOf<String>()
        cmds += "esetmissteam ${md5Hex(PLAYER_NAME)} $color ${t.name}"
        cmds += "egrave ${t.grave}"
        cmds += "efort ${engineFort(t.fort)}"
        cmds += "evoicepack ${t.voicepack}"
        cmds += "eflag ${t.flag}"
        for (i in 0 until Team.MAX_HOGS) {
            cmds += "eaddmisshh 0 100 ${t.hogNames[i]}"
            cmds += "ehat ${t.hat}"
        }
        return cmds
    }

    /**
     * Safety net: the "random fort" marker is resolved before launch
     * ([FortPicker], called from GameLauncher). Should one ever reach here,
     * send a real fort — the engine treats a missing fort image as a fatal
     * error while generating a forts map.
     */
    private fun engineFort(fort: String): String =
        if (fort == Team.FORT_RANDOM) Team.FORT_FALLBACK else fort

    fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
