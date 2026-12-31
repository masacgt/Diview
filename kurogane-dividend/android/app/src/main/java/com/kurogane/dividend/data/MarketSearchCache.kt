package com.kurogane.dividend.data

internal class SearchResultCache(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMillis: Long = 24 * 60 * 60 * 1_000L,
    private val maxEntries: Int = 100
) {
    private data class Entry(val loadedAt: Long, val hits: List<CloudflareSearchHit>)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    private var generation: String? = null

    @Synchronized fun observeGeneration(value: String?) {
        if (value.isNullOrBlank()) return
        if (generation != value) entries.clear()
        generation = value
    }

    @Synchronized fun forgetCode(code: String) {
        entries.entries.removeAll { entry -> entry.value.hits.any { it.code == code } }
    }

    @Synchronized fun get(query: String): List<CloudflareSearchHit>? {
        val entry = entries[query] ?: return null
        if (nowMillis() - entry.loadedAt !in 0 until ttlMillis) {
            entries.remove(query)
            return null
        }
        return entry.hits
    }

    @Synchronized fun matching(query: String): List<CloudflareSearchHit> {
        val needle = java.text.Normalizer.normalize(query.trim(), java.text.Normalizer.Form.NFKC)
            .lowercase(java.util.Locale.ROOT)
        if (needle.isEmpty()) return emptyList()
        val now = nowMillis()
        val iterator = entries.entries.iterator()
        val matches = linkedMapOf<String, CloudflareSearchHit>()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (now - entry.loadedAt !in 0 until ttlMillis) {
                iterator.remove()
                continue
            }
            entry.hits.forEach { hit ->
                val code = java.text.Normalizer.normalize(hit.code, java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
                val name = java.text.Normalizer.normalize(hit.name, java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
                if (code.contains(needle) || name.contains(needle)) matches.putIfAbsent(hit.code, hit)
            }
        }
        return matches.values.take(30)
    }

    @Synchronized fun put(query: String, hits: List<CloudflareSearchHit>) {
        // Search identity can be retained longer than market values. Quotes are refreshed separately.
        entries[query] = Entry(nowMillis(), hits.map { hit ->
            hit.copy(cachedPrice = null, annualDividendPerShare = null, marketYieldRate = null,
                isNoDividendConfirmed = false, yieldSource = null, quoteDate = null)
        })
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
}

internal class SearchQuoteCache(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMillis: Long = 24 * 60 * 60 * 1_000L,
    private val maxEntries: Int = 1_000
) {
    private data class Entry(val loadedAt: Long, val quote: CloudflareSearchQuote)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    @Synchronized fun get(codes: Collection<String>): Map<String, CloudflareSearchQuote> {
        val now = nowMillis()
        return buildMap {
            codes.forEach { raw ->
                val code = raw.trim().uppercase(java.util.Locale.ROOT)
                val entry = this@SearchQuoteCache.entries[code] ?: return@forEach
                if (now - entry.loadedAt !in 0 until ttlMillis) this@SearchQuoteCache.entries.remove(code)
                else put(code, entry.quote)
            }
        }
    }

    @Synchronized fun put(quotes: Map<String, CloudflareSearchQuote>) {
        val now = nowMillis()
        quotes.forEach { (raw, quote) ->
            val code = raw.trim().uppercase(java.util.Locale.ROOT)
            if (code.isNotEmpty()) entries[code] = Entry(now, quote)
        }
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
}

internal data class CachedSearchCatalogQuotes(
    val loadedAtElapsedMillis: Long,
    val quotesByCode: Map<String, CloudflareSearchQuote>
)
