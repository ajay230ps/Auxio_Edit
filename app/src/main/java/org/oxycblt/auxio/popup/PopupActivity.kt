package org.oxycblt.auxio.popup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.google.android.material.slider.Slider
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ActivityPopupBinding
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.util.isNight

/**
 * Translucent popup shown when an audio file is opened from another app.
 *
 * STEP 4: plays the opened file with the shared player in [PopupPlayerHolder], shows title/artist/
 * album from the file's tags (falls back to the filename). With the headphones toggle on, a
 * foreground [PopupService] keeps the audio alive after this popup closes.
 */
@AndroidEntryPoint
class PopupActivity : AppCompatActivity() {
    @Inject lateinit var uiSettings: UISettings
    private val viewModel: PopupViewModel by viewModels()
    private lateinit var binding: ActivityPopupBinding

    private val handler = Handler(Looper.getMainLooper())
    private var seeking = false
    private var fileName: String = ""

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val ticker =
        object : Runnable {
            override fun run() {
                updateProgress()
                handler.postDelayed(this, 250)
            }
        }

    private val playerListener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) updateDuration()
                // Playback finished: close the popup (toggle on or off).
                if (playbackState == Player.STATE_ENDED) finish()
                updatePlayButton()
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                updateMetadata()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updatePlayButton()
            }

            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                        this@PopupActivity,
                        "Can't play this file: ${error.errorCodeName}",
                        Toast.LENGTH_LONG,
                    )
                    .show()
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupTheme()
        binding = ActivityPopupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        sizeCard()

        // Opened from the notification (no file) but nothing is playing any more: just close.
        val openedWithFile = intent?.data != null
        if (!openedWithFile && !viewModel.hasPlayer) {
            finish()
            return
        }

        // Tap on the dimmed area outside the card closes the popup.
        binding.popupRoot.setOnClickListener { finish() }

        // Opening a file always starts with the toggle OFF (and ends any earlier background
        // playback, since the new file replaces it). Rotation restores the saved state, and
        // reopening from the notification reflects the running background playback.
        binding.popupKeepPlaying.isChecked =
            when {
                savedInstanceState != null ->
                    savedInstanceState.getBoolean(KEY_KEEP_PLAYING, false)
                openedWithFile -> false
                else -> viewModel.isKeepAlive
            }
        if (savedInstanceState == null && openedWithFile) applyKeepPlaying(false)
        // Only real taps run this (not programmatic changes). A tap toggles isChecked first.
        binding.popupKeepPlaying.setOnClickListener {
            val keep = binding.popupKeepPlaying.isChecked
            applyKeepPlaying(keep)
            val msg = if (keep) "Will keep playing in background" else "Will stop when closed"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        // The player drives the play/pause button state (see toggleCheckedStateOnClick in XML).
        binding.popupPlayPause.setOnClickListener { viewModel.togglePlaying() }

        binding.popupSeek.addOnSliderTouchListener(
            object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    seeking = true
                }

                override fun onStopTrackingTouch(slider: Slider) {
                    viewModel.player.seekTo(slider.value.toLong())
                    seeking = false
                }
            }
        )

        binding.popupFilename.isSelected = true
        binding.popupSubtitle.isSelected = true
        viewModel.player.addListener(playerListener)
        handler.post(ticker)

        handleIntent(intent)
        updateDuration()
        updatePlayButton()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.data != null) {
            // A new file replaces the current one; toggle resets to off.
            binding.popupKeepPlaying.isChecked = false
            applyKeepPlaying(false)
        }
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_KEEP_PLAYING, binding.popupKeepPlaying.isChecked)
    }

    override fun onStop() {
        super.onStop()
        // onStop fires on Home / app switch / screen off, NOT when the notification shade or
        // quick settings are pulled down (those only change window focus).
        if (!isChangingConfigurations) {
            if (!binding.popupKeepPlaying.isChecked) {
                viewModel.stop()
            }
            finish()
        }
    }

    override fun onDestroy() {
        // Detach before super.onDestroy(), which may clear the ViewModel and release the player.
        handler.removeCallbacks(ticker)
        viewModel.removeListener(playerListener)
        super.onDestroy()
    }

    /**
     * Phones: full width. Tablets (smallest width >= 600dp): full width in portrait, centered at
     * [TABLET_LANDSCAPE_WIDTH_FRACTION] of the screen width in landscape. The activity is
     * recreated on rotation, so this runs again for the new orientation.
     */
    private fun sizeCard() {
        val config = resources.configuration
        val tablet = config.smallestScreenWidthDp >= 600
        val landscape = config.screenWidthDp > config.screenHeightDp
        val params = binding.popupCard.layoutParams as FrameLayout.LayoutParams
        params.width =
            if (tablet && landscape) {
                (config.screenWidthDp * TABLET_LANDSCAPE_WIDTH_FRACTION * resources.displayMetrics.density)
                    .toInt()
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
        params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        binding.popupCard.layoutParams = params
    }

    /** Toggle on: keep audio alive via the foreground service. Toggle off: stop that service. */
    private fun applyKeepPlaying(keep: Boolean) {
        viewModel.setKeepAlive(keep)
        if (keep) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
                // Without it the audio still plays, but the notification stays hidden.
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            PopupService.start(this)
        } else {
            PopupService.stop(this)
        }
    }

    private fun handleIntent(intent: Intent?) {
        val uri = intent?.data
        fileName =
            if (uri != null) {
                displayName(uri) ?: getString(R.string.popup_unknown_file)
            } else {
                viewModel.fileName.ifEmpty { getString(R.string.popup_unknown_file) }
            }
        updateMetadata()
        if (uri != null) {
            viewModel.open(uri, fileName)
        }
    }

    private fun updateMetadata() {
        val metadata = viewModel.player.mediaMetadata
        val title = metadata.title?.toString()?.takeIf { it.isNotBlank() }
        val subtitle =
            listOfNotNull(metadata.artist, metadata.albumTitle)
                .map { it.toString() }
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        binding.popupFilename.text = title ?: fileName
        binding.popupSubtitle.text = subtitle
        binding.popupSubtitle.isVisible = subtitle.isNotEmpty()

        // Embedded cover art, if the file has any.
        val art = metadata.artworkData
        val cover = art?.let { decodeCover(it) }
        binding.popupCover.setImageBitmap(cover)
        binding.popupCover.isVisible = cover != null
    }

    /** Decode embedded art downsampled to roughly 256px so huge covers don't cost much memory. */
    private fun decodeCover(data: ByteArray): Bitmap? =
        runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 256 &&
                    bounds.outHeight / (sample * 2) >= 256) {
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

    private fun updatePlayButton() {
        val player = viewModel.player
        binding.popupPlayPause.isChecked =
            player.playWhenReady && player.playbackState != Player.STATE_ENDED
    }

    private fun updateDuration() {
        val duration = viewModel.player.duration
        if (duration != C.TIME_UNSET && duration > 0) {
            binding.popupSeek.valueTo = duration.toFloat()
        }
    }

    private fun updateProgress() {
        if (seeking) return
        val slider = binding.popupSeek
        val position = viewModel.player.currentPosition.toFloat()
        slider.value = position.coerceIn(slider.valueFrom, slider.valueTo)
    }

    private fun displayName(uri: Uri?): String? {
        if (uri == null) return null
        if (uri.scheme == "content") {
            runCatching {
                contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) {
                            return cursor.getString(index)
                        }
                    }
            }
        }
        return uri.lastPathSegment
    }

    private fun setupTheme() {
        AppCompatDelegate.setDefaultNightMode(uiSettings.theme)
        if (isNight && uiSettings.useBlackTheme) {
            setTheme(uiSettings.accent.blackTheme)
        } else {
            setTheme(uiSettings.accent.theme)
        }
        // Re-apply translucency on top of the accent theme.
        theme.applyStyle(R.style.ThemeOverlay_Auxio_Popup, true)
    }

    private companion object {
        const val KEY_KEEP_PLAYING = "popup.keep_playing"

        /** Share of the screen width the card takes on a tablet in landscape. */
        const val TABLET_LANDSCAPE_WIDTH_FRACTION = 0.5f
    }
}
