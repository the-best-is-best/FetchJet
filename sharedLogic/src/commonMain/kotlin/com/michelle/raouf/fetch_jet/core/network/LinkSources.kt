package com.michelle.raouf.fetch_jet.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

object LinkSources {
    data class Source(val url: String, val cookie: String)

    private const val KEPT = 200
    private val known = MutableStateFlow<Map<String, Source>>(emptyMap())

    fun remember(request: ExternalDownloadRequest) {
        val source = request.sourceUrl
        val usable = source != request.url &&
                (source.startsWith("http://", true) || source.startsWith("https://", true))
        known.update { all ->
            val rest = all - request.url
            if (!usable) rest
            else (rest + (request.url to Source(source, request.sourceCookie))).let { next ->
                if (next.size > KEPT) next - next.keys.first() else next
            }
        }
    }

    fun of(url: String): Source? = known.value[url]
}
