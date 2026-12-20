package org.hedgewars.android.ui.online

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import org.hedgewars.android.R
import org.hedgewars.android.data.NetAccounts
import org.hedgewars.android.data.UserPrefs
import org.hedgewars.android.net.NetAuth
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
 * Both are remembered, so a returning player only has to press the button. A
 * password is only asked for when the server says the nickname is registered;
 * everybody else walks in as a guest.
 */
@Composable
fun OnlineConnectScreen(nav: NavController) {
    val context = LocalContext.current
    val prefs = remember { UserPrefs(context) }
    val accounts = remember { NetAccounts(context) }

    var nick by remember { mutableStateOf(prefs.netNick) }
    var server by remember { mutableStateOf(prefs.netServer) }
    // Server being connected to: the official one, or the address typed below.
    var target by remember { mutableStateOf(prefs.netServer) }
    var status by remember { mutableStateOf<String?>(null) }
    var nickTaken by remember { mutableStateOf(false) }
    var retryNick by remember { mutableStateOf("") }

    // Registered nickname waiting for its password; null when none is asked.
    var passwordFor by remember { mutableStateOf<String?>(null) }
    var passwordWrong by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var rememberPassword by remember { mutableStateOf(true) }
    // What was just typed, kept until the server tells us whether it is right.
    var typedHash by remember { mutableStateOf<String?>(null) }

    val phase by NetSession.phase.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        NetSession.events.collect { event ->
            when (event) {
                is NetEvent.NickTaken -> {
                    retryNick = "${event.nick}_"
                    nickTaken = true
                    status = null
                }
                is NetEvent.PasswordNeeded -> {
                    passwordFor = event.nick
                    passwordWrong = false
                    password = ""
                }
                is NetEvent.AuthFailed -> {
                    accounts.forget(target, event.nick)
                    passwordFor = event.nick
                    passwordWrong = true
                    password = ""
                    status = null
                }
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
            typedHash?.let {
                if (rememberPassword) accounts.save(target, NetSession.nick, it)
                else accounts.forget(target, NetSession.nick)
            }
            nav.navigate("onlineLobby") { popUpTo("online") { inclusive = true } }
        }
    }

    fun connect(address: String, newHash: String? = null) {
        val name = nick.trim()
        if (name.isEmpty() || address.isEmpty()) return
        target = address
        typedHash = newHash
        status = context.getString(R.string.online_connecting)
        NetService.start(context)
        NetSession.attach(context)
        NetSession.connect(
            host = address.substringBefore(':'),
            port = address.substringAfter(':', "").toIntOrNull() ?: NetProtocol.DEFAULT_PORT,
            wantedNick = name,
            savedHash = newHash ?: accounts.hash(address, name),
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
            HwButton(
                text = stringResource(R.string.online_connect_official),
                onClick = { connect(NetProtocol.OFFICIAL_SERVER) },
                modifier = Modifier.fillMaxWidth(),
                enabled = nick.isNotBlank() && phase != NetSession.Phase.CONNECTING,
            )
        }

        HwPanel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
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
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            HwButton(
                text = stringResource(R.string.online_connect),
                onClick = { connect(server.trim()) },
                modifier = Modifier.fillMaxWidth(),
                primary = false,
                enabled = nick.isNotBlank() && server.isNotBlank() &&
                    phase != NetSession.Phase.CONNECTING,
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
                        NetSession.retryNick(nick, accounts.hash(target, nick))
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

    passwordFor?.let { registered ->
        fun cancel() {
            passwordFor = null
            password = ""
            status = null
            NetSession.disconnect()
        }
        AlertDialog(
            onDismissRequest = { cancel() },
            title = {
                Text(
                    stringResource(
                        if (passwordWrong) R.string.online_password_wrong
                        else R.string.online_password_title
                    )
                )
            },
            text = {
                Column {
                    Text(stringResource(R.string.online_password_body, registered))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.online_password)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = rememberPassword,
                                role = Role.Checkbox,
                                onValueChange = { rememberPassword = it },
                            )
                            .padding(vertical = 8.dp),
                    ) {
                        Checkbox(checked = rememberPassword, onCheckedChange = null)
                        Text(
                            stringResource(R.string.online_password_remember),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = password.isNotEmpty(),
                    onClick = {
                        val hash = NetAuth.passwordHash(password)
                        passwordFor = null
                        password = ""
                        // A wrong password ends the connection, so trying again
                        // means starting over.
                        if (phase == NetSession.Phase.CONNECTING) {
                            typedHash = hash
                            NetSession.submitPassword(hash)
                        } else {
                            nick = registered
                            connect(target, hash)
                        }
                    },
                ) { Text(stringResource(R.string.common_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { cancel() }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}
