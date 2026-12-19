package org.oxycblt.auxio.popup

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.media3.common.Player
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Thin wrapper: the real player lives in [PopupPlayerHolder] so it can outlive the popup. */
@HiltViewModel
class PopupViewModel @Inject constructor(private val holder: PopupPlayerHolder) : ViewModel() {
    init {
        holder.attachUi()
    }

    val player: Player
        get() = holder.player

    val hasPlayer: Boolean
        get() = holder.hasPlayer

    val isKeepAlive: Boolean
        get() = holder.keepAlive

    val fileName: String
        get() = holder.fileName

    val coverStatus: String
        get() = holder.coverStatus

    fun cover(): Bitmap? = holder.currentCover()

    fun addCoverListener(listener: () -> Unit) = holder.addCoverListener(listener)

    fun removeCoverListener(listener: () -> Unit) = holder.removeCoverListener(listener)

    fun open(uri: Uri, name: String) = holder.open(uri, name)

    fun togglePlaying() = holder.togglePlaying()

    fun stop() = holder.pause()

    fun setKeepAlive(keep: Boolean) {
        holder.keepAlive = keep
    }

    fun removeListener(listener: Player.Listener) = holder.removeListener(listener)

    override fun onCleared() {
        holder.detachUi()
    }
}
