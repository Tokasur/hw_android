package org.hedgewars.android.ui.online

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import org.hedgewars.android.net.NetEvent
import org.hedgewars.android.net.NetService
import org.hedgewars.android.net.NetSession
import org.hedgewars.android.net.RoomInfo
import org.hedgewars.android.ui.common.HwButton
import org.hedgewars.android.ui.common.HwPanel
import org.hedgewars.android.ui.common.HwScreen
import org.hedgewars.android.ui.common.SectionHeader
import org.hedgewars.android.ui.theme.HwColors

/**
 * The lobby: rooms to join, who else is connected, and chat.
 */
@Composable
fun LobbyScreen(nav: NavController) {
    val context = LocalContext.current

    val phase by NetSession.phase.collectAsStateWithLifecycle()
    val rooms by NetSession.rooms.collectAsStateWithLifecycle()
    val players by NetSession.lobbyPlayers.collectAsStateWithLifecycle()
    val chat by NetSession.lobbyChat.collectAsStateWithLifecycle()
    val motd by NetSession.motd.collectAsStateWithLifecycle()

    var creating by remember { mutableStateOf(false) }
    var newRoomName by remember { mutableStateOf("") }
    var passwordFor by remember { mutableStateOf<String?>(null) }
    var password by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        NetSession.events.collect { event ->
            when (event) {
                is NetEvent.RoomPasswordNeeded -> password = ""
                is NetEvent.Warning -> notice = event.message
                is NetEvent.Error -> notice = event.message
                is NetEvent.Kicked -> notice = event.reason
                else -> Unit
            }
        }
    }

    // The session drives navigation: entering a room, or losing the connection,
    // can both happen without anyone touching this screen.
    LaunchedEffect(phase) {
        when (phase) {
            NetSession.Phase.ROOM, NetSession.Phase.GAME -> nav.navigate("onlineRoom")
            NetSession.Phase.IDLE -> nav.navigate("online") {
                popUpTo("onlineLobby") { inclusive = true }
            }
            else -> Unit
        }
    }

    HwScreen(
        title = stringResource(R.string.online_lobby_title),
        onBack = {
            NetSession.disconnect()
            NetService.stop(context)
        },
    ) {
        motd?.takeIf { it.isNotBlank() }?.let {
            HwPanel(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(
                    // Servers put HTML links in here; strip the tags rather
                    // than render them.
                    it.replace(Regex("<[^>]*>"), "").trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = HwColors.TextMuted,
                )
            }
        }

        notice?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = HwColors.Amber,
                modifier = Modifier.padding(bottom = 8.dp).clickable { notice = null },
            )
        }

        HwButton(
            text = stringResource(R.string.online_create_room),
            onClick = { newRoomName = ""; creating = true },
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        )

        HwPanel(Modifier.fillMaxWidth()) {
            // Desktop rooms are on the same server but closed to us.
            val (ours, others) = rooms.partition { it.compatible }
            SectionHeader(stringResource(R.string.online_rooms, ours.size))
            if (ours.isEmpty()) {
                Text(
                    stringResource(R.string.online_no_rooms),
                    style = MaterialTheme.typography.bodyMedium,
                    color = HwColors.TextMuted,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (room in ours) {
                        RoomRow(room) {
                            if (room.locked) {
                                password = ""
                                passwordFor = room.name
                            } else {
                                NetSession.joinRoom(room.name)
                            }
                        }
                    }
                }
            }
            if (others.isNotEmpty()) {
                Text(
                    stringResource(R.string.online_rooms_hidden, others.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = HwColors.TextMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        HwPanel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            SectionHeader(stringResource(R.string.online_players, players.size))
            Text(
                players.joinToString(", ") { it.nick },
                style = MaterialTheme.typography.bodySmall,
                color = HwColors.TextMuted,
            )
        }

        HwPanel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            SectionHeader(stringResource(R.string.online_chat))
            ChatPanel(lines = chat, onSend = { NetSession.sendChat(it) })
        }
    }

    if (creating) {
        NameDialog(
            title = stringResource(R.string.online_create_room),
            label = stringResource(R.string.online_room_name),
            value = newRoomName,
            onValueChange = { newRoomName = it },
            onConfirm = {
                creating = false
                NetSession.createRoom(newRoomName.trim())
            },
            onDismiss = { creating = false },
        )
    }

    passwordFor?.let { roomName ->
        NameDialog(
            title = stringResource(R.string.online_room_password_title),
            label = stringResource(R.string.online_room_password),
            value = password,
            onValueChange = { password = it },
            onConfirm = {
                passwordFor = null
                NetSession.joinRoom(roomName, password)
            },
            onDismiss = { passwordFor = null },
        )
    }
}

@Composable
private fun RoomRow(room: RoomInfo, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                room.name,
                style = MaterialTheme.typography.titleSmall,
                color = HwColors.TextLight,
            )
            Text(
                buildString {
                    append(stringResource(R.string.online_room_line, room.players, room.master))
                    if (room.map.isNotBlank()) append(" · ${room.map}")
                    if (room.script.isNotBlank() && room.script != "Normal") {
                        append(" · ${room.script}")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = HwColors.TextMuted,
            )
        }
        val badge = when {
            room.inGame -> stringResource(R.string.online_room_in_game)
            room.locked -> stringResource(R.string.online_room_locked)
            room.joinsRestricted -> stringResource(R.string.online_room_closed)
            else -> null
        }
        badge?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = HwColors.Gold)
        }
    }
}

@Composable
private fun NameDialog(
    title: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(enabled = value.isNotBlank(), onClick = onConfirm) {
                Text(stringResource(R.string.common_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
