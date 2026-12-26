package com.streamnator.app.ui.player

/**
 * What the player can switch between. Held in memory because lists with thousands of
 * entries are too large for an Intent.
 */
object PlayerQueue {
    class Item(val title: String, val subtitle: String, val image: String?, val url: String, val channelId: Long,
        val series: String = "", val seriesId: String = "")

    var items = emptyList<Item>()
        private set
    var index = 0
    var live = true
        private set
    var autoNext = false
        private set

    fun set(items: List<Item>, index: Int, live: Boolean, autoNext: Boolean) {
        this.items = items
        this.index = index.coerceAtLeast(0)
        this.live = live
        this.autoNext = autoNext
    }
}

