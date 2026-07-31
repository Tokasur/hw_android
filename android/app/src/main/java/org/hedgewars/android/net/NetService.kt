package org.hedgewars.android.net

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

/**
 * Keeps the menu process alive for as long as a server connection is open.
 *
 * A match runs in the game process, which means no visible Activity here — and
 * a process without one is a candidate for being killed. Since the server
 * connection lives on this side and has to survive the match, we hold a
 * started service for the duration: that alone moves the process out of the
 * "cached" bucket.
 *
 * Not a foreground service: there is nothing worth a permanent notification,
 * and the game is on screen the whole time anyway. If devices turn out to kill
 * us mid-match regardless, this is where that decision gets revisited.
 */
class NetService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        START_NOT_STICKY

    companion object {
        fun start(context: Context) {
            val app = context.applicationContext
            runCatching { app.startService(Intent(app, NetService::class.java)) }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, NetService::class.java)) }
        }
    }
}
