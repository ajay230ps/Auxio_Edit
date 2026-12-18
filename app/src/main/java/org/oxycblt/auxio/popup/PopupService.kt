package org.oxycblt.auxio.popup

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R

/**
 * Keeps the popup's audio alive after the popup closes (keep-playing toggle on). Shows a simple
 * media-style notification backed by a MediaSession (artwork, seekbar, lock screen and headset
 * controls). Tapping it reopens the popup. Started by the popup while it is visible, because
 * Android restricts starting foreground services from the background.
 */
@AndroidEntryPoint
class PopupService : Service() {
    @Inject lateinit var holder: PopupPlayerHolder

    private var session: MediaSessionCompat? = null
    private var lastArt: ByteArray? = null
    private var lastCover: Bitmap? = null

    private val listener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) stopSelf() else refresh()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = refresh()

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = refresh()

            override fun onTimelineChanged(timeline: Timeline, reason: Int) = refresh()

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) = refresh()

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
        session =
            MediaSessionCompat(this, "auxio.popup").apply {
                setSessionActivity(openPopupIntent())
                setCallback(
                    object : MediaSessionCompat.Callback() {
                        override fun onPlay() {
                            if (holder.hasPlayer) holder.player.play()
                        }

                        override fun onPause() {
                            holder.pause()
                        }

                        override fun onSeekTo(pos: Long) {
                            if (holder.hasPlayer) holder.player.seekTo(pos)
                        }

                        override fun onStop() {
                            holder.pause()
                            stopSelf()
                        }
                    }
                )
                isActive = true
            }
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
        session?.isActive = false
        session?.release()
        session = null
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
        updateSession()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    /** Mirror the player into the MediaSession so Android draws the standard media controls. */
    private fun updateSession() {
        val session = session ?: return
        val player = holder.player
        val metadata = player.mediaMetadata
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it >= 0 } ?: -1L

        val art = metadata.artworkData
        if (art !== lastArt) {
            lastArt = art
            lastCover = art?.let { decodeCover(it) }
        }

        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, titleOf(metadata))
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, metadata.artist?.toString())
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, metadata.albumTitle?.toString())
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                .apply {
                    lastCover?.let { putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
                }
                .build()
        )

        val state =
            when {
                player.playbackState == Player.STATE_BUFFERING -> PlaybackStateCompat.STATE_BUFFERING
                player.playbackState == Player.STATE_ENDED -> PlaybackStateCompat.STATE_STOPPED
                player.playWhenReady -> PlaybackStateCompat.STATE_PLAYING
                else -> PlaybackStateCompat.STATE_PAUSED
            }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SEEK_TO or
                        PlaybackStateCompat.ACTION_STOP
                )
                .setState(
                    state,
                    player.currentPosition,
                    if (state == PlaybackStateCompat.STATE_PLAYING) 1f else 0f,
                )
                .build()
        )
    }

    private fun titleOf(metadata: MediaMetadata): String =
        metadata.title?.toString()?.takeIf { it.isNotBlank() } ?: holder.fileName

    /** Embedded art, downsampled to roughly 512px. */
    private fun decodeCover(data: ByteArray): Bitmap? =
        runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 512 &&
                    bounds.outHeight / (sample * 2) >= 512) {
                    sample *= 2
                }
                BitmapFactory.decodeByteArray(
                    data,
                    0,
                    data.size,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )
            }
            .getOrNull()

    /** Tapping the notification (or the media card) reopens the popup for the current audio. */
    private fun openPopupIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, PopupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun buildNotification(): Notification {
        val player = holder.player
        val metadata = player.mediaMetadata
        val title = titleOf(metadata)
        val subtitle =
            listOfNotNull(metadata.artist, metadata.albumTitle)
                .map { it.toString() }
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED

        val toggle = servicePendingIntent(ACTION_TOGGLE, 1)
        val stop = servicePendingIntent(ACTION_STOP, 2)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_auxio_24)
            .setContentTitle(title)
            .setContentText(subtitle.takeIf { it.isNotEmpty() })
            .setContentIntent(openPopupIntent())
            .setDeleteIntent(stop)
            .setLargeIcon(lastCover)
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
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session?.sessionToken)
                    .setShowActionsInCompactView(0, 1)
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
