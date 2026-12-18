package org.oxycblt.auxio.popup

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.MainActivity
import org.oxycblt.auxio.R

/**
 * Keeps the popup's audio alive after the popup closes (keep-playing toggle on). Shows a simple
 * notification with play/pause and stop; tapping it opens the full Auxio app. Started by the popup
 * while it is visible, because Android restricts starting foreground services from the background.
 */
@AndroidEntryPoint
class PopupService : Service() {
    @Inject lateinit var holder: PopupPlayerHolder

    private val listener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) stopSelf() else refresh()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = refresh()

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = refresh()

            override fun onPlayerError(error: PlaybackException) {
                stopSelf()
            }
        }

    override fun onCreate() {
        super.onCreate()
        if (!holder.hasPlayer) {
            stopSelf()
            return
        }
        NotificationManagerCompat.from(this)
            .createNotificationChannel(
                NotificationChannelCompat.Builder(
                        CHANNEL_ID,
                        NotificationManagerCompat.IMPORTANCE_LOW,
                    )
                    .setName("Popup playback")
                    .build()
            )
        holder.player.addListener(listener)
        promote()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!holder.hasPlayer) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_TOGGLE -> holder.togglePlaying()
            ACTION_STOP -> {
                holder.pause()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        promote()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        holder.removeListener(listener)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        holder.keepAlive = false
        holder.releaseIfUnused()
        super.onDestroy()
    }

    private fun refresh() {
        if (holder.hasPlayer) promote()
    }

    /** Enter the foreground, or update the existing notification. */
    private fun promote() {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    private fun buildNotification(): Notification {
        val player = holder.player
        val metadata = player.mediaMetadata
        val title = metadata.title?.toString()?.takeIf { it.isNotBlank() } ?: holder.fileName
        val subtitle =
            listOfNotNull(metadata.artist, metadata.albumTitle)
                .map { it.toString() }
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED

        val openApp =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val toggle = servicePendingIntent(ACTION_TOGGLE, 1)
        val stop = servicePendingIntent(ACTION_STOP, 2)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_auxio_24)
            .setContentTitle(title)
            .setContentText(subtitle.takeIf { it.isNotEmpty() })
            .setContentIntent(openApp)
            .setDeleteIntent(stop)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_24,
                if (playing) "Pause" else "Play",
                toggle,
            )
            .addAction(R.drawable.ic_close_24, "Stop", stop)
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle().setShowActionsInCompactView(0, 1)
            )
            .build()
    }

    private fun servicePendingIntent(action: String, code: Int): PendingIntent =
        PendingIntent.getService(
            this,
            code,
            Intent(this, PopupService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    companion object {
        private const val CHANNEL_ID = "auxio.popup.playback"
        private const val NOTIFICATION_ID = 0x5075
        private const val ACTION_TOGGLE = "org.oxycblt.auxio.popup.TOGGLE"
        private const val ACTION_STOP = "org.oxycblt.auxio.popup.STOP"

        fun start(context: Context) {
            context.startService(Intent(context, PopupService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PopupService::class.java))
        }
    }
}
