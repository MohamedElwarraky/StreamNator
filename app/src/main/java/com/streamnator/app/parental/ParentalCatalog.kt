package com.streamnator.app.parental

/** A provider snapshot; history and saved category hints are not authoritative. */
class ParentalCatalog {
    data class Entry(val id: String, val category: String, val url: String? = null)

    private data class Index(
        val categories: Set<String>,
        val ids: Map<String, String?>,
        val urls: Map<String, String?>
    )

    private var account: Long? = null
    private var seriesRevision = 0L
    private val indexes = mutableMapOf<String, Index>()
    private val episodes = mutableMapOf<String, String?>()

    @Synchronized
    fun reset(account: Long?) {
        this.account = account
        indexes.clear()
        episodes.clear()
        seriesRevision++
    }

    @Synchronized
    fun replace(account: Long, kind: String, categories: Set<String>, entries: List<Entry>) {
        if (account != this.account) return
        val ids = mutableMapOf<String, String?>()
        val urls = mutableMapOf<String, String?>()
        fun add(index: MutableMap<String, String?>, key: String, category: String?) {
            if (key.isEmpty()) return
            if (index.containsKey(key) && index[key] != category) index[key] = null
            else if (!index.containsKey(key)) index[key] = category
        }
        entries.forEach {
            val category = it.category.takeIf { category -> category.isNotEmpty() && category in categories }
            add(ids, it.id, category)
            it.url?.let { url -> add(urls, url, category) }
        }
        indexes[kind] = Index(categories.toSet(), ids, urls)
        if (kind == "Series") {
            episodes.clear()
            seriesRevision++
        }
    }

    @Synchronized
    fun category(account: Long, kind: String, id: String): String? =
        if (account == this.account) indexes[kind]?.ids?.get(id) else null

    @Synchronized
    fun containsCategory(account: Long, kind: String, category: String): Boolean =
        account == this.account && category.isNotEmpty() &&
            indexes[kind]?.categories?.contains(category) == true

    @Synchronized
    fun urlCategory(account: Long, kind: String, url: String): String? =
        if (account != this.account) null
        else if (kind == "Series" && episodes.containsKey(url)) episodes[url]
        else indexes[kind]?.urls?.get(url)

    @Synchronized
    fun seriesRevision(): Long = seriesRevision

    @Synchronized
    fun registerEpisodes(account: Long, seriesId: String, urls: List<String>, revision: Long) {
        if (revision != seriesRevision) return
        val category = category(account, "Series", seriesId) ?: return
        urls.forEach { url ->
            if (url.isNotEmpty()) {
                if (episodes.containsKey(url) && episodes[url] != category) episodes[url] = null
                else if (!episodes.containsKey(url)) episodes[url] = category
            }
        }
    }
}
