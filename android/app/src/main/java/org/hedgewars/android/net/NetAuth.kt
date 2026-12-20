package org.hedgewars.android.net

import org.hedgewars.android.config.ConfigSerializer
import java.security.MessageDigest
import java.util.UUID

/**
 * Proof of identity for nicknames registered on hedgewars.org
 * (newnetclient.cpp, maybeSendPassword).
 *
 * The password never travels, not even hashed on its own: the server picks a
 * salt, we pick another, and each side shows it can hash the shared secret
 * with both. The order of the two salts differs between the two proofs, so
 * neither can be replayed as the other.
 */
object NetAuth {

    /** Shortest server salt the desktop accepts; a shorter one is suspicious. */
    const val MIN_SALT = 16

    /**
     * The secret as the website stores it. Anyone holding this can log in, so
     * treat it like the password itself.
     */
    fun passwordHash(password: String): String = ConfigSerializer.md5Hex(password)

    /** What we send, and what the server must answer. */
    class Challenge(
        serverSalt: String,
        passwordHash: String,
        val clientSalt: String = newSalt(),
        private val protocol: Int = NetProtocol.VERSION,
    ) {
        val clientProof = proof(clientSalt, serverSalt, passwordHash)
        val serverProof = proof(serverSalt, clientSalt, passwordHash)

        private fun proof(salt1: String, salt2: String, passwordHash: String): String =
            MessageDigest.getInstance("SHA-1")
                .digest("$salt1$salt2$passwordHash$protocol!hedgewars".toByteArray())
                .joinToString("") { "%02x".format(it) }
    }

    private fun newSalt() = "{${UUID.randomUUID()}}"
}
