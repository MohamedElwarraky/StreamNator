package com.streamnator.app.ui.player

/**
 * What the player can switch between. Held in memory because lists with thousands of
 * entries are too large for an Intent.
 */
object PlayerQueue {
    class Item(val title: String, val subtitle: String, val image: String?, val url: String, val channelId: Long,
        val series: String = "", val seriesId: String = "", val finale: Boolean = false,
        val providerCategoryId: String = "")

    var items = emptyList<Item>()
        private set
    var index = 0
    var live = true
        private set
    var autoNext = false
        private set
    /** Start where the first item stopped, without asking. */
    var resume = false
        private set

    fun set(items: List<Item>, index: Int, live: Boolean, autoNext: Boolean, resume: Boolean = false) {
        this.resume = resume
        this.items = items
        this.index = index.coerceAtLeast(0)
        this.live = live
        this.autoNext = autoNext
    }
}

