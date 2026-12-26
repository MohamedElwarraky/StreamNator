package com.streamnator.app.util

import android.widget.ImageView
import coil.load

/** Always issues a request, so recycled rows never keep the previous item's image. */
fun ImageView.loadArtwork(url: String?) {
    load(url?.takeIf { it.isNotBlank() }) {
        crossfade(true)
        placeholder(android.R.drawable.ic_media_play)
        error(android.R.drawable.ic_media_play)
        fallback(android.R.drawable.ic_media_play)
    }
}

