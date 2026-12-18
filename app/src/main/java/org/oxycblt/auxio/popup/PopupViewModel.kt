package org.oxycblt.auxio.popup

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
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
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import org.oxycblt.auxio.playback.replaygain.DenormalizedMediaCodecAudioRenderer
import org.oxycblt.auxio.playback.state.PlaybackStateManager

/**
 * Owns the popup's own ExoPlayer, built with the same decoder stack as Auxio's player (FFmpeg
 * renderer first, then MediaCodec) so ALAC and other formats behave the same. No ReplayGain.
 *
 * STEP 2: the player lives and dies with this ViewModel. Background playback (service) comes later.
 */
@HiltViewModel
@OptIn(UnstableApi::class)
class PopupViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val playbackManager: PlaybackStateManager,
    private val extractorsFactory: ExtractorsFactory,
) : ViewModel() {
    val player: ExoPlayer = buildPlayer()
    private var currentUri: Uri? = null

    /** Start playing [uri]. Does nothing if this exact file is already loaded (e.g. rotation). */
    fun open(uri: Uri) {
        if (uri == currentUri) return
        currentUri = uri
        // Pause Auxio's own player so the two never play over each other.
        playbackManager.playing(false)
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.playWhenReady = true
    }

    fun togglePlaying() {
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.play()
        } else if (player.playWhenReady) {
            player.pause()
        } else {
            player.play()
        }
    }

    fun stop() {
        player.pause()
    }

    override fun onCleared() {
        player.release()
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
