package com.ajay.auxiopopup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.ajay.auxiopopup.databinding.ActivityPopupBinding
import com.google.android.material.slider.Slider

class PopupActivity : AppCompatActivity() {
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

    private val coverListener: () -> Unit = { updateMetadata() }

    private val playerListener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) updateDuration()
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
        binding = ActivityPopupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        sizeCard()

        val openedWithFile = intent?.data != null
        if (!openedWithFile && !viewModel.hasPlayer) {
            finish()
            return
        }

        binding.popupRoot.setOnClickListener { finish() }

        binding.popupKeepPlaying.isChecked =
            when {
                savedInstanceState != null ->
                    savedInstanceState.getBoolean(KEY_KEEP_PLAYING, false)
                openedWithFile -> false
                else -> viewModel.isKeepAlive
            }
        if (savedInstanceState == null && openedWithFile) applyKeepPlaying(false)

        binding.popupKeepPlaying.setOnClickListener {
            val keep = binding.popupKeepPlaying.isChecked
            applyKeepPlaying(keep)
            val msg = if (keep) "Will keep playing in background" else "Will stop when closed"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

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
        viewModel.addCoverListener(coverListener)
        handler.post(ticker)

        handleIntent(intent)
        updateDuration()
        updatePlayButton()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.data != null) {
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
        if (!isChangingConfigurations) {
            if (!binding.popupKeepPlaying.isChecked) {
                viewModel.stop()
            }
            finish()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        viewModel.removeListener(playerListener)
        viewModel.removeCoverListener(coverListener)
        super.onDestroy()
    }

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

    private fun applyKeepPlaying(keep: Boolean) {
        viewModel.setKeepAlive(keep)
        if (keep) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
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

        val cover = viewModel.cover()
        binding.popupCover.setImageBitmap(cover)
        binding.popupCover.isVisible = cover != null
    }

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

    private companion object {
        const val KEY_KEEP_PLAYING = "popup.keep_playing"
        const val TABLET_LANDSCAPE_WIDTH_FRACTION = 0.5f
    }
}
