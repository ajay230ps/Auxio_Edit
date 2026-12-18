package org.oxycblt.auxio.popup

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ActivityPopupBinding
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.util.isNight

/**
 * Translucent popup shown when an audio file is opened from another app.
 *
 * STEP 1: UI shell and close behavior only. No playback yet.
 */
@AndroidEntryPoint
class PopupActivity : AppCompatActivity() {
    @Inject lateinit var uiSettings: UISettings
    private lateinit var binding: ActivityPopupBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupTheme()
        binding = ActivityPopupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Tap on the dimmed area outside the card closes the popup.
        binding.popupRoot.setOnClickListener { finish() }

        // Toggle always starts OFF on a fresh open. Only survives rotation.
        binding.popupKeepPlaying.isChecked =
            savedInstanceState?.getBoolean(KEY_KEEP_PLAYING, false) ?: false
        binding.popupKeepPlaying.addOnCheckedChangeListener { _, checked ->
            val msg =
                if (checked) "Will keep playing in background" else "Will stop when closed"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        binding.popupFilename.isSelected = true
        showFile(intent?.data)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A new file replaces the current one; toggle resets to off.
        binding.popupKeepPlaying.isChecked = false
        showFile(intent.data)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_KEEP_PLAYING, binding.popupKeepPlaying.isChecked)
    }

    override fun onStop() {
        super.onStop()
        // onStop fires on Home / app switch, NOT when the notification shade or quick
        // settings are pulled down (those only change window focus).
        if (!isChangingConfigurations) {
            // STEP 3+: if the toggle is off, stop playback here before finishing.
            finish()
        }
    }

    private fun showFile(uri: Uri?) {
        binding.popupFilename.text = displayName(uri) ?: getString(R.string.popup_unknown_file)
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
    }
}
