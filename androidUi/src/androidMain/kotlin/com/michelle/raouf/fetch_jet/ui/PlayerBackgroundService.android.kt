package com.michelle.raouf.fetch_jet.ui

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

class PlayerBackgroundService : MediaSessionService() {

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = current

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = current
        if (session == null) stopSelf()
        else if (!isSessionAdded(session)) addSession(session)
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        pauseAllPlayersAndStopSelf()
    }

    companion object {
        private var current: MediaSession? = null

        fun start(context: Context, player: Player) {
            release()
            val builder = MediaSession.Builder(context, player)
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                builder.setSessionActivity(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE))
            }
            current = builder.build()
            runCatching { context.startService(Intent(context, PlayerBackgroundService::class.java)) }
        }

        fun stop(context: Context) {
            release()
            context.stopService(Intent(context, PlayerBackgroundService::class.java))
        }

        private fun release() {
            current?.release()
            current = null
        }
    }
}
