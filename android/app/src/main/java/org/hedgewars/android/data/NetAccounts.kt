package org.hedgewars.android.data

import android.content.Context
import androidx.core.content.edit

/**
 * Remembered logins for registered nicknames, one per server and nickname.
 *
 * Holds the password's hash, which is enough to log in. Hence its own file,
 * left out of cloud backups and device transfers (xml/backup_rules and
 * xml/data_extraction_rules). Keyed by server so that a hash saved for one
 * server is never used to answer another.
 */
class NetAccounts(context: Context) {
    private val prefs = context.getSharedPreferences("net_accounts", Context.MODE_PRIVATE)

    fun hash(server: String, nick: String): String? = prefs.getString(key(server, nick), null)

    fun save(server: String, nick: String, hash: String) =
        prefs.edit { putString(key(server, nick), hash) }

    fun forget(server: String, nick: String) = prefs.edit { remove(key(server, nick)) }

    private fun key(server: String, nick: String) =
        "${server.trim().lowercase()}\n${nick.lowercase()}"
}
