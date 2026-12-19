package org.oxycblt.auxio.popup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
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

    // --- Cover art -------------------------------------------------------------------------
    // Primary source: Android's MediaMetadataRetriever (reads embedded pictures independently of
    // ExoPlayer). Fallback: the artwork bytes ExoPlayer itself exposes.
    private val mainHandler = Handler(Looper.getMainLooper())
    private val coverExecutor = Executors.newSingleThreadExecutor()
    private val coverListeners = CopyOnWriteArraySet<() -> Unit>()
    private var coverToken = 0
    private var retrieverCover: Bitmap? = null
    private var retrieverStatus = "pending"
    private var exoArt: ByteArray? = null
    private var exoCover: Bitmap? = null
    private var exoStatus = "none"

    /** TEMPORARY diagnostics: where cover art came from, or why it is missing. */
    val coverStatus: String
        get() = "retriever: $retrieverStatus, exo: $exoStatus"

    fun addCoverListener(listener: () -> Unit) {
        coverListeners.add(listener)
    }

    fun removeCoverListener(listener: () -> Unit) {
        coverListeners.remove(listener)
    }

    /** The cover for the current file, or null if none could be read. */
    fun currentCover(): Bitmap? {
        retrieverCover?.let {
            return it
        }
        val art = exo?.mediaMetadata?.artworkData
        if (art == null) {
            exoArt = null
            exoCover = null
            exoStatus = "none"
            return null
        }
        if (art !== exoArt) {
            exoArt = art
            exoCover = decodeCover(art)
            exoStatus =
                if (exoCover != null) "ok ${art.size / 1024}KB"
                else "decode failed ${art.size / 1024}KB"
        }
        return exoCover
    }

    private fun loadCoverAsync(uri: Uri) {
        val token = ++coverToken
        retrieverCover = null
        retrieverStatus = "pending"
        coverExecutor.execute {
            var bitmap: Bitmap? = null
            var status = "unknown"
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val bytes = retriever.embeddedPicture
                if (bytes == null) {
                    status = "no picture"
                } else {
                    bitmap = decodeCover(bytes)
                    status =
                        if (bitmap != null) "ok ${bytes.size / 1024}KB"
                        else "decode failed ${bytes.size / 1024}KB"
                }
            } catch (e: Exception) {
                status = "error ${e.javaClass.simpleName}"
            } finally {
                runCatching { retriever.release() }
            }
            mainHandler.post {
                if (token == coverToken) {
                    retrieverCover = bitmap
                    retrieverStatus = status
                    coverListeners.forEach { it() }
                }
            }
        }
    }

    /** Decode embedded art, downsampled to roughly 512px so huge covers stay cheap. */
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
        loadCoverAsync(uri)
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
            coverToken++
            retrieverCover = null
            exoArt = null
            exoCover = null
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
