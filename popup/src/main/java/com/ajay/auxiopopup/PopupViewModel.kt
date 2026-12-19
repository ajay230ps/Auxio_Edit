package com.ajay.auxiopopup

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.media3.common.Player

class PopupViewModel(application: Application) : AndroidViewModel(application) {
    private val holder = PopupPlayerHolder.getInstance(application)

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
