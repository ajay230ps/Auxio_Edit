package com.ajay.auxiopopup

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
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

@OptIn(UnstableApi::class)
class PopupPlayerHolder private constructor(private val context: Context) {
    private var exo: ExoPlayer? = null
    private var currentUri: Uri? = null
    private var uiCount = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val coverExecutor = Executors.newSingleThreadExecutor()
    private val coverListeners = CopyOnWriteArraySet<() -> Unit>()
    private var coverToken = 0
    private var retrieverCover: Bitmap? = null
    private var exoArt: ByteArray? = null
    private var exoCover: Bitmap? = null

    private val extractorsFactory = ExtractorsFactory {
        arrayOf(
            FlacExtractor(FlacExtractor.FLAG_DISABLE_ARTWORK_METADATA),
            WavExtractor(),
            FragmentedMp4Extractor(
                DefaultSubtitleParserFactory.UNSUPPORTED,
                FragmentedMp4Extractor.FLAG_DISABLE_ARTWORK_METADATA,
            ),
            Mp4Extractor(
                DefaultSubtitleParserFactory.UNSUPPORTED,
                Mp4Extractor.FLAG_DISABLE_ARTWORK_METADATA,
            ),
            OggExtractor(OggExtractor.FLAG_DISABLE_ARTWORK_METADATA),
            MatroskaExtractor(DefaultSubtitleParserFactory.UNSUPPORTED),
            AdtsExtractor(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING),
            Mp3Extractor(
                Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING or
                    Mp3Extractor.FLAG_DISABLE_ARTWORK_METADATA,
            ),
        )
    }

    fun addCoverListener(listener: () -> Unit) {
        coverListeners.add(listener)
    }

    fun removeCoverListener(listener: () -> Unit) {
        coverListeners.remove(listener)
    }

    fun currentCover(): Bitmap? {
        retrieverCover?.let { return it }
        val art = exo?.mediaMetadata?.artworkData
        if (art == null) {
            exoArt = null
            exoCover = null
            return null
        }
        if (art !== exoArt) {
            exoArt = art
            exoCover = decodeCover(art)
        }
        return exoCover
    }

    private fun loadCoverAsync(uri: Uri) {
        val token = ++coverToken
        retrieverCover = null
        coverExecutor.execute {
            val retriever = MediaMetadataRetriever()
            val bitmap =
                try {
                    retriever.setDataSource(context, uri)
                    retriever.embeddedPicture?.let { decodeCover(it) }
                } catch (e: Exception) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
            mainHandler.post {
                if (token == coverToken) {
                    retrieverCover = bitmap
                    coverListeners.forEach { it() }
                }
            }
        }
    }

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

    var fileName: String = ""
        private set

    var keepAlive = false

    val hasPlayer: Boolean
        get() = exo != null

    val player: ExoPlayer
        get() = exo ?: buildPlayer().also { exo = it }

    fun open(uri: Uri, name: String) {
        fileName = name
        if (uri == currentUri && exo != null) return
        currentUri = uri
        loadCoverAsync(uri)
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

    companion object {
        @Volatile private var instance: PopupPlayerHolder? = null

        fun getInstance(context: Context): PopupPlayerHolder =
            instance
                ?: synchronized(this) {
                    instance
                        ?: PopupPlayerHolder(context.applicationContext).also { instance = it }
                }
    }
}
