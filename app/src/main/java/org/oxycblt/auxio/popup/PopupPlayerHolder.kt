package org.oxycblt.auxio.popup

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.oxycblt.auxio.playback.replaygain.DenormalizedMediaCodecAudioRenderer
import org.oxycblt.auxio.playback.state.PlaybackStateManager

/**
 * Process-wide owner of the popup's ExoPlayer, so it can outlive the popup activity when the
 * keep-playing toggle is on. The player is released once nothing needs it: no popup on screen AND
 * no background service. Everything here runs on the main thread.
 */
@Singleton
@OptIn(UnstableApi::class)
class PopupPlayerHolder
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val playbackManager: PlaybackStateManager,
    private val extractorsFactory: ExtractorsFactory,
) {
    private var exo: ExoPlayer? = null
    private var currentUri: Uri? = null
    private var uiCount = 0

    /** Name shown when the file has no title tag. */
    var fileName: String = ""
        private set

    /** True while the user wants playback to continue after the popup closes. */
    var keepAlive = false

    val hasPlayer: Boolean
        get() = exo != null

    val player: ExoPlayer
        get() = exo ?: buildPlayer().also { exo = it }

    /** Start playing [uri]. Does nothing if this exact file is already loaded. */
    fun open(uri: Uri, name: String) {
        fileName = name
        if (uri == currentUri && exo != null) return
        currentUri = uri
        // Pause Auxio's own player so the two never play over each other.
        playbackManager.playing(false)
        val p = player
        p.setMediaItem(MediaItem.fromUri(uri))
        p.prepare()
        p.playWhenReady = true
    }

    fun togglePlaying() {
        val p = exo ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0)
            p.play()
        } else if (p.playWhenReady) {
            p.pause()
        } else {
            p.play()
        }
    }

    fun pause() {
        exo?.pause()
    }

    fun removeListener(listener: Player.Listener) {
        exo?.removeListener(listener)
    }

    fun attachUi() {
        uiCount++
    }

    fun detachUi() {
        uiCount--
        releaseIfUnused()
    }

    fun releaseIfUnused() {
        if (uiCount <= 0 && !keepAlive) {
            exo?.release()
            exo = null
            currentUri = null
        }
    }

    private fun buildPlayer(): ExoPlayer {
        val audioSink = DefaultAudioSink.Builder(context).build()
        val renderers = RenderersFactory { handler, _, audioListener, _, _ ->
            arrayOf<BaseRenderer>(
                FfmpegAudioRenderer(handler, audioListener, audioSink),
                DenormalizedMediaCodecAudioRenderer(
                    context,
                    MediaCodecSelector.DEFAULT,
                    handler,
                    audioListener,
                    audioSink,
                ),
            )
        }
        // DefaultDataSource (not Auxio's content-only one) so file:// URIs also work.
        val mediaSourceFactory =
            ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context), extractorsFactory)
        return ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .build()
    }
}
