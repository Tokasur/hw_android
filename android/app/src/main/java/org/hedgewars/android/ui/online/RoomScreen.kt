package org.hedgewars.android.ui.online

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import org.hedgewars.android.R
import org.hedgewars.android.config.FortPicker
import org.hedgewars.android.config.GameConfig
import org.hedgewars.android.config.MapGen
import org.hedgewars.android.config.Scheme
import org.hedgewars.android.config.WeaponSet
import org.hedgewars.android.data.GamePaths
import org.hedgewars.android.data.MissionsRepository
import org.hedgewars.android.data.PackContentIndex
import org.hedgewars.android.data.SchemesRepository
import org.hedgewars.android.data.TeamsRepository
import org.hedgewars.android.data.WeaponSetsRepository
import org.hedgewars.android.net.NetEvent
import org.hedgewars.android.net.NetGameSetup
import org.hedgewars.android.net.NetSession
import org.hedgewars.android.net.NetTeamEntry
import org.hedgewars.android.ui.newgame.MapKind
import org.hedgewars.android.ui.newgame.MapPicker
import org.hedgewars.android.ui.newgame.ThemePicker
import org.hedgewars.android.ui.newgame.toGen
import org.hedgewars.android.ui.common.DifficultyBadge
import org.hedgewars.android.ui.common.DropdownPicker
import org.hedgewars.android.ui.common.HwButton
import org.hedgewars.android.ui.common.HwChip
import org.hedgewars.android.ui.common.HwPanel
import org.hedgewars.android.ui.common.HwScreen
import org.hedgewars.android.ui.common.SectionHeader
import org.hedgewars.android.ui.theme.HwColors

/**
 * A room, in both roles.
 *
 * The host sets the rules up and starts the match; everyone else sees what the
 * host chose and says when they are ready. Both add their own teams. The
 * server is the authority throughout: it hands out colours, caps hedgehog
 * counts and clears everyone's ready flag after a round, and this screen
 * simply shows whatever it last said.
 */
@Composable
fun RoomScreen(nav: NavController) {
    val context = LocalContext.current
    val teamsRepo = remember { TeamsRepository(context) }
    val schemesRepo = remember { SchemesRepository(context) }
    val weaponsRepo = remember { WeaponSetsRepository(context) }
    val paths = remember { GamePaths(context) }
    val packIndex = remember { PackContentIndex(paths.userDataDir) }
    val missions = remember { MissionsRepository(paths) }

    val phase by NetSession.phase.collectAsStateWithLifecycle()
    val room by NetSession.room.collectAsStateWithLifecycle()
    val chat by NetSession.roomChat.collectAsStateWithLifecycle()
    var notice by remember { mutableStateOf<String?>(null) }

    // The session has to turn the room's style title into a script path when
    // the match starts, and only this side can read the installed data.
    LaunchedEffect(Unit) {
        NetSession.useStyleResolver { title ->
            missions.gameStyles().firstOrNull { it.title == title }?.script
        }
        NetSession.useContentCheck { setup, teams ->
            describe(context, missions.missing(contentOf(setup, teams)))
        }
    }

    LaunchedEffect(Unit) {
        NetSession.events.collect { event ->
            when (event) {
                is NetEvent.Warning -> notice = event.message
                is NetEvent.Error -> notice = event.message
                else -> Unit
            }
        }
    }

    // Leaving the room is not always our decision: a kick, the host closing
    // the room or a lost connection all land here.
    LaunchedEffect(phase) {
        if (phase != NetSession.Phase.ROOM && phase != NetSession.Phase.GAME) {
            nav.popBackStack()
        }
    }

    val state = room ?: return

    // Rooms carry names, not files: whoever lacks a map or theme would crash
    // on loading, and whoever lacks the style would play by other rules.
    val needed = contentOf(state.setup, state.teams)
    val missing = remember(needed) { describe(context, missions.missing(needed)) }
    val downloaded = remember(needed) { describe(context, missions.downloaded(needed)) }

    // The host may switch to something we lack after we said we were ready.
    LaunchedEffect(missing, state.myReady) {
        if (missing.isNotEmpty() && state.myReady && !state.isChief && !state.inGame) {
            NetSession.toggleReady()
        }
    }

    HwScreen(title = state.name, onBack = { NetSession.partRoom() }) {
        notice?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = HwColors.Amber,
                modifier = Modifier.padding(bottom = 8.dp).clickable { notice = null },
            )
        }

        if (!state.setup.supported) {
            HwPanel(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(
                    stringResource(R.string.online_unsupported_map),
                    style = MaterialTheme.typography.bodyMedium,
                    color = HwColors.Amber,
                )
            }
        }

        if (missing.isNotEmpty()) {
            HwPanel(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(
                    stringResource(R.string.online_content_missing, missing.joinToString("\n")),
                    style = MaterialTheme.typography.bodyMedium,
                    color = HwColors.Amber,
                )
                HwButton(
                    text = stringResource(R.string.online_content_open),
                    onClick = { nav.navigate("dlc") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    primary = false,
                )
            }
        } else if (downloaded.isNotEmpty()) {
            HwPanel(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(
                    stringResource(
                        R.string.online_content_downloaded, downloaded.joinToString("\n"),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = HwColors.TextMuted,
                )
            }
        }

        HwPanel(Modifier.fillMaxWidth()) {
            SectionHeader(stringResource(R.string.online_players, state.players.size))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (player in state.players) {
                    val label = buildString {
                        append(player.nick)
                        if (player.master) append(" ★")
                    }
                    HwChip(text = label, selected = player.ready, onClick = {})
                }
            }
        }

        HwPanel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            SectionHeader(stringResource(R.string.online_settings))
            if (state.isChief) {
                MasterSettings(state.setup, paths, packIndex, missions, schemesRepo, weaponsRepo)
            } else {
                SettingRow(stringResource(R.string.online_map), mapLabel(state.setup))
                SettingRow(stringResource(R.string.online_theme), state.setup.theme)
                SettingRow(stringResource(R.string.online_scheme), state.setup.scheme.name)
                SettingRow(stringResource(R.string.online_weapons), state.setup.ammo.name)
                if (state.setup.script != NO_SCRIPT) {
                    SettingRow(stringResource(R.string.online_style), state.setup.script)
                }
            }
        }

        HwPanel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            SectionHeader(stringResource(R.string.online_teams))
            if (state.teams.isEmpty()) {
                Text(
                    stringResource(R.string.online_no_teams),
                    style = MaterialTheme.typography.bodyMedium,
                    color = HwColors.TextMuted,
                )
            }
            for (team in state.teams) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                team.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = HwColors.TextLight,
                            )
                            // A team can be played by its owner's AI rather
                            // than by the owner — the desktop shows the bot
                            // level too. Without it, whoever added a CPU team
                            // just watches it play.
                            if (team.difficulty > 0) {
                                DifficultyBadge(team.difficulty, Modifier.padding(start = 8.dp))
                            }
                        }
                        Text(
                            stringResource(
                                R.string.online_team_line, team.hogCount, team.owner,
                            ) + if (team.local) " · ${stringResource(R.string.online_team_mine)}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (team.local) HwColors.Gold else HwColors.TextMuted,
                        )
                    }
                    if (team.local && !state.inGame) {
                        HwChip(
                            text = stringResource(R.string.online_team_remove),
                            selected = false,
                            onClick = { NetSession.removeTeam(team.name) },
                        )
                    }
                }
            }

            if (state.teams.any { it.difficulty > 0 }) {
                Text(
                    stringResource(R.string.online_team_ai_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = HwColors.TextMuted,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            // Only our own count as used: a name taken by someone else is
            // sorted out by NetSession.addTeam.
            val used = state.myTeams.map { it.originalName }.toSet()
            val available = teamsRepo.list().filter { it.name !in used }
            if (available.isNotEmpty() && !state.inGame) {
                SectionHeader(
                    stringResource(R.string.online_add_team),
                    Modifier.padding(top = 8.dp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (team in available) {
                        HwChip(
                            text = if (team.difficulty > 0) {
                                "${team.name} ${"★".repeat(team.difficulty.coerceAtMost(5))}"
                            } else {
                                team.name
                            },
                            selected = false,
                            onClick = {
                                // "Random fort" is our own marker; everyone
                                // else would go looking for a fort by that
                                // name. Roll it here, before it goes out.
                                NetSession.addTeam(
                                    team.copy(
                                        fort = FortPicker.resolve(team.fort, missions.forts()),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }

        val canPlay = state.setup.supported && missing.isEmpty() && state.myTeams.isNotEmpty()
        if (state.isChief) {
            HwButton(
                text = stringResource(R.string.online_start),
                onClick = { NetSession.startGame() },
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                enabled = canPlay && !state.inGame,
            )
        } else {
            HwButton(
                text = if (state.myReady) stringResource(R.string.online_not_ready)
                else stringResource(R.string.online_ready),
                onClick = { NetSession.toggleReady() },
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                primary = !state.myReady,
                enabled = canPlay && !state.inGame,
            )
        }

        HwPanel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            SectionHeader(stringResource(R.string.online_chat))
            ChatPanel(lines = chat, onSend = { NetSession.sendChat(it) })
        }
    }
}

/** What playing this match takes, out of what can be downloaded separately. */
private fun contentOf(setup: NetGameSetup, teams: List<NetTeamEntry>) =
    MissionsRepository.MatchContent(
        map = setup.map.takeIf { setup.isNamedMap },
        theme = setup.theme,
        style = setup.script.takeIf { it != NO_SCRIPT },
        // Only drawn, and only fatal when absent, in fort matches.
        forts = if (setup.mapgen == MapGen.FORTS.id) teams.map { it.fort }.distinct() else emptyList(),
    )

private fun describe(context: Context, c: MissionsRepository.MatchContent): List<String> =
    listOfNotNull(
        c.map?.let { context.getString(R.string.online_content_map, it) },
        c.theme?.let { context.getString(R.string.online_content_theme, it) },
        c.style?.let { context.getString(R.string.online_content_style, it) },
    ) + c.forts.map { context.getString(R.string.online_content_fort, it) }

/** Room settings the host can change; everyone else sees them read-only. */
@Composable
private fun MasterSettings(
    setup: NetGameSetup,
    paths: GamePaths,
    packIndex: PackContentIndex,
    missions: MissionsRepository,
    schemesRepo: SchemesRepository,
    weaponsRepo: WeaponSetsRepository,
) {
    val namedMaps = remember { missions.multiplayerMaps() }
    val themes = remember { missions.themes() }
    val styles = remember { missions.gameStyles() }

    // Sliders move continuously; publishing every intermediate value would
    // flood the room with settings nobody asked for. Hold the value here and
    // send it once the finger settles.
    var pendingSize by remember(setup.featureSize) { mutableStateOf(setup.featureSize.toFloat()) }
    LaunchedEffect(pendingSize) {
        if (pendingSize.toInt() != setup.featureSize) {
            kotlinx.coroutines.delay(SETTLE_MS)
            NetSession.setMap(
                mapgen = setup.mapgen,
                template = setup.template,
                mazeSize = setup.mazeSize,
                featureSize = pendingSize.toInt(),
                map = setup.map,
            )
        }
    }

    fun publishKind(kind: MapKind) {
        val map = when (kind) {
            MapKind.RANDOM -> MAP_RANDOM
            MapKind.MAZE -> MAP_MAZE
            MapKind.PERLIN -> MAP_PERLIN
            MapKind.FORTS -> MAP_FORTS
            MapKind.NAMED -> namedMaps.firstOrNull() ?: return
        }
        NetSession.setMap(
            mapgen = kind.toGen().id,
            template = setup.template,
            mazeSize = setup.mazeSize,
            featureSize = setup.featureSize,
            map = map,
        )
    }

    MapPicker(
        dataDir = paths.dataDir,
        packIndex = packIndex,
        kind = kindOf(setup),
        onKind = { publishKind(it) },
        namedMaps = namedMaps,
        selectedMap = setup.map.takeIf { setup.isNamedMap },
        onSelectMap = { name ->
            NetSession.setMap(
                mapgen = MapGen.REGULAR.id,
                template = setup.template,
                mazeSize = setup.mazeSize,
                featureSize = setup.featureSize,
                map = name,
            )
        },
        featureSize = pendingSize,
        onFeatureSize = { pendingSize = it },
        fortDistance = pendingSize,
        onFortDistance = { pendingSize = it },
        seed = setup.seed,
        onReseed = { NetSession.setSeed(GameConfig.newSeed()) },
        // The desktop's own range: this value is read by other players too.
        featureRange = 1f..25f,
    )

    SectionHeader(stringResource(R.string.online_theme), Modifier.padding(top = 12.dp))
    ThemePicker(paths.dataDir, packIndex, themes, setup.theme) { NetSession.setTheme(it) }

    val style = styles.firstOrNull { it.title == setup.script }
    DropdownPicker(
        label = stringResource(R.string.online_style),
        options = listOf(NO_SCRIPT) + styles.map { it.title },
        selected = setup.script,
        onSelected = { picked ->
            NetSession.setScript(picked)
            // A style's .cfg can pin the scheme and the weapons (the desktop
            // rule): apply its choice at once, so nobody ends up on a
            // combination the style cannot play.
            styles.firstOrNull { it.title == picked }?.let { s ->
                s.scheme?.let {
                    val name = if (it == MissionsRepository.GameStyle.LOCKED) Scheme.DEFAULT.name else it
                    NetSession.setScheme(schemesRepo.resolve(name))
                }
                s.weapons?.let {
                    val name = if (it == MissionsRepository.GameStyle.LOCKED) WeaponSet.DEFAULT.name else it
                    NetSession.setAmmo(weaponsRepo.resolve(name))
                }
            }
        },
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    )
    DropdownPicker(
        label = stringResource(R.string.online_scheme),
        options = schemesRepo.all().map { it.name },
        selected = setup.scheme.name,
        onSelected = { NetSession.setScheme(schemesRepo.resolve(it)) },
        enabled = style?.scheme == null,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    DropdownPicker(
        label = stringResource(R.string.online_weapons),
        options = weaponsRepo.all().map { it.name },
        selected = setup.ammo.name,
        onSelected = { NetSession.setAmmo(weaponsRepo.resolve(it)) },
        enabled = style?.weapons == null,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

/** Which map mode the room's settings describe. */
private fun kindOf(setup: NetGameSetup): MapKind = when {
    setup.isNamedMap -> MapKind.NAMED
    setup.mapgen == MapGen.MAZE.id -> MapKind.MAZE
    setup.mapgen == MapGen.PERLIN.id -> MapKind.PERLIN
    setup.mapgen == MapGen.FORTS.id -> MapKind.FORTS
    else -> MapKind.RANDOM
}

@Composable
private fun mapLabel(setup: NetGameSetup): String = when (kindOf(setup)) {
    MapKind.NAMED -> setup.map
    MapKind.MAZE -> stringResource(R.string.map_kind_maze)
    MapKind.PERLIN -> stringResource(R.string.map_kind_perlin)
    MapKind.FORTS -> stringResource(R.string.map_kind_forts)
    MapKind.RANDOM -> stringResource(R.string.map_kind_random)
}

/** Map tokens the room uses for generated terrain (MapModel.cpp). */
private const val MAP_RANDOM = "+rnd+"
private const val MAP_MAZE = "+maze+"
private const val MAP_PERLIN = "+perlin+"
private const val MAP_FORTS = "+forts+"

/** The room's game style when there is no script. */
private const val NO_SCRIPT = "Normal"

/** How long a slider must stay still before its value is published. */
private const val SETTLE_MS = 400L

@Composable
private fun SettingRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = HwColors.TextMuted,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, color = HwColors.TextLight)
    }
}
