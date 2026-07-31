package org.hedgewars.android.ui.online

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.hedgewars.android.R
import org.hedgewars.android.net.ChatLine
import org.hedgewars.android.ui.common.HwButton
import org.hedgewars.android.ui.theme.HwColors

/**
 * Chat log plus its input line, shared by the lobby and the room.
 *
 * Anything starting with '/' is passed through untouched: that is how voting
 * and the other server commands work without a screen of their own.
 */
@Composable
fun ChatPanel(
    lines: List<ChatLine>,
    onSend: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    fun submit() {
        val text = draft.trim()
        if (text.isEmpty()) return
        onSend(text)
        draft = ""
    }

    Column(modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(lines) { line -> ChatRow(line) }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(stringResource(R.string.online_chat_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                modifier = Modifier.weight(1f),
            )
            HwButton(
                text = stringResource(R.string.online_chat_send),
                onClick = { submit() },
                modifier = Modifier.weight(0.4f),
                primary = false,
                enabled = draft.isNotBlank(),
            )
        }
    }
}

@Composable
private fun ChatRow(line: ChatLine) {
    val color = when (line.kind) {
        ChatLine.Kind.SERVER -> HwColors.Gold
        ChatLine.Kind.WARNING -> HwColors.Amber
        ChatLine.Kind.ERROR -> HwColors.Amber
        ChatLine.Kind.JOIN, ChatLine.Kind.LEAVE -> HwColors.TextMuted
        else -> HwColors.TextLight
    }
    val text = when (line.kind) {
        ChatLine.Kind.ME -> "* ${line.nick} ${line.text}"
        ChatLine.Kind.JOIN -> stringResource(R.string.online_chat_joined, line.nick)
        ChatLine.Kind.LEAVE ->
            if (line.text.isEmpty()) stringResource(R.string.online_chat_left, line.nick)
            else stringResource(R.string.online_chat_left_reason, line.nick, line.text)
        ChatLine.Kind.SERVER -> line.text
        else -> "${line.nick}: ${line.text}"
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        fontStyle = if (line.kind == ChatLine.Kind.ME) FontStyle.Italic else FontStyle.Normal,
    )
}
