package org.hedgewars.android.ui.online

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import org.hedgewars.android.R
import org.hedgewars.android.data.UserPrefs
import org.hedgewars.android.net.NetEvent
import org.hedgewars.android.net.NetProtocol
import org.hedgewars.android.net.NetService
import org.hedgewars.android.net.NetSession
import org.hedgewars.android.ui.common.HwButton
import org.hedgewars.android.ui.common.HwPanel
import org.hedgewars.android.ui.common.HwScreen
import org.hedgewars.android.ui.common.SectionHeader
import org.hedgewars.android.ui.common.safeBack
import org.hedgewars.android.ui.theme.HwColors

/**
 * Pick a nickname and a server, and connect.
 *
 * Both are remembered, so a returning player only has to press the button. No
 * account and no password: this targets servers that let guests in, which is
 * how the desktop frontend behaves on anything but the official server.
 */
@Composable
fun OnlineConnectScreen(nav: NavController) {
    val context = LocalContext.current
    val prefs = remember { UserPrefs(context) }

    var nick by remember { mutableStateOf(prefs.netNick) }
    var server by remember { mutableStateOf(prefs.netServer) }
    var status by remember { mutableStateOf<String?>(null) }
    var nickTaken by remember { mutableStateOf(false) }
    var retryNick by remember { mutableStateOf("") }

    val phase by NetSession.phase.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        NetSession.events.collect { event ->
            when (event) {
                is NetEvent.NickTaken -> {
                    retryNick = "${event.nick}_"
                    nickTaken = true
                    status = null
                }
                is NetEvent.AccountRequired ->
                    status = context.getString(R.string.online_error_account)
                is NetEvent.Disconnected ->
                    status = event.reason ?: context.getString(R.string.online_error_disconnected)
                is NetEvent.Error -> status = event.message
                else -> Unit
            }
        }
    }

    // Reaching the lobby is the signal that the handshake went through.
    LaunchedEffect(phase) {
        if (phase == NetSession.Phase.LOBBY) {
            prefs.netNick = NetSession.nick
            prefs.netServer = server.trim()
            nav.navigate("onlineLobby") { popUpTo("online") { inclusive = true } }
        }
    }

    fun connect() {
        val name = nick.trim()
        val address = server.trim()
        if (name.isEmpty() || address.isEmpty()) return
        status = context.getString(R.string.online_connecting)
        NetService.start(context)
        NetSession.attach(context)
        NetSession.connect(
            host = address.substringBefore(':'),
            port = address.substringAfter(':', "").toIntOrNull() ?: NetProtocol.DEFAULT_PORT,
            wantedNick = name,
        )
    }

    HwScreen(
        title = stringResource(R.string.menu_online),
        onBack = {
            NetSession.disconnect()
            NetService.stop(context)
            nav.safeBack()
        },
    ) {
        HwPanel(Modifier.fillMaxWidth()) {
            SectionHeader(stringResource(R.string.online_identity))
            OutlinedTextField(
                value = nick,
                onValueChange = { nick = it },
                label = { Text(stringResource(R.string.online_nick)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.online_nick_help),
                style = MaterialTheme.typography.bodySmall,
                color = HwColors.TextMuted,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )

            SectionHeader(stringResource(R.string.online_server))
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text(stringResource(R.string.online_server_address)) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.online_server_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.online_server_help, NetProtocol.DEFAULT_PORT),
                style = MaterialTheme.typography.bodySmall,
                color = HwColors.TextMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        status?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = HwColors.Amber,
                modifier = Modifier.padding(top = 12.dp),
            )
        }

        HwButton(
            text = stringResource(R.string.online_connect),
            onClick = { connect() },
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            enabled = nick.isNotBlank() && server.isNotBlank() &&
                phase != NetSession.Phase.CONNECTING,
        )
    }

    if (nickTaken) {
        AlertDialog(
            onDismissRequest = { nickTaken = false },
            title = { Text(stringResource(R.string.online_nick_taken_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.online_nick_taken_body))
                    OutlinedTextField(
                        value = retryNick,
                        onValueChange = { retryNick = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = retryNick.isNotBlank(),
                    onClick = {
                        nick = retryNick.trim()
                        nickTaken = false
                        NetSession.retryNick(nick)
                    },
                ) { Text(stringResource(R.string.common_ok)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    nickTaken = false
                    NetSession.disconnect()
                }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}
