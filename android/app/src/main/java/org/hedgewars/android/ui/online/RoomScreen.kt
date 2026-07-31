package org.hedgewars.android.ui.online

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
import org.hedgewars.android.data.GamePaths
import org.hedgewars.android.data.MissionsRepository
import org.hedgewars.android.data.SchemesRepository
import org.hedgewars.android.data.TeamsRepository
import org.hedgewars.android.data.WeaponSetsRepository
import org.hedgewars.android.net.NetEvent
import org.hedgewars.android.net.NetSession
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
    val missions = remember { MissionsRepository(GamePaths(context)) }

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
                DropdownPicker(
                    label = stringResource(R.string.online_scheme),
                    options = schemesRepo.all().map { it.name },
                    selected = state.setup.scheme.name,
                    onSelected = { NetSession.setScheme(schemesRepo.resolve(it)) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
                DropdownPicker(
                    label = stringResource(R.string.online_weapons),
                    options = weaponsRepo.all().map { it.name },
                    selected = state.setup.ammo.name,
                    onSelected = { NetSession.setAmmo(weaponsRepo.resolve(it)) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
                DropdownPicker(
                    label = stringResource(R.string.online_theme),
                    options = missions.themes(),
                    selected = state.setup.theme,
                    onSelected = { NetSession.setTheme(it) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                SettingRow(stringResource(R.string.online_scheme), state.setup.scheme.name)
                SettingRow(stringResource(R.string.online_weapons), state.setup.ammo.name)
                SettingRow(stringResource(R.string.online_theme), state.setup.theme)
                SettingRow(
                    stringResource(R.string.online_map),
                    state.setup.map.ifBlank { "—" },
                )
                if (state.setup.script != "Normal") {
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
                        Text(
                            team.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = HwColors.TextLight,
                        )
                        Text(
                            stringResource(
                                R.string.online_team_line, team.hogCount, team.owner,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = HwColors.TextMuted,
                        )
                    }
                    if (team.local) {
                        HwChip(
                            text = stringResource(R.string.online_team_remove),
                            selected = false,
                            onClick = { NetSession.removeTeam(team.name) },
                        )
                    }
                }
            }

            val mine = state.teams.filter { it.local }.map { it.name }.toSet()
            val available = teamsRepo.list().filter { it.name !in mine }
            if (available.isNotEmpty() && !state.inGame) {
                SectionHeader(
                    stringResource(R.string.online_add_team),
                    Modifier.padding(top = 8.dp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (team in available) {
                        HwChip(
                            text = team.name,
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

        val canPlay = state.setup.supported && state.myTeams.isNotEmpty()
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
