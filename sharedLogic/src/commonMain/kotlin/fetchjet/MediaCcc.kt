package fetchjet

import kotlinx.serialization.json.*

data class Recording(val url: String, val mimeType: String, val height: Int?, val language: String?)
data class Event(val title: String, val recordings: List<Recording>) {
    val heights = recordings.mapNotNull { it.height }.distinct().sortedDescending()
}

object MediaCcc {
    private val page = Regex("""https://media\.ccc\.de/v/([A-Za-z0-9_-]{1,180})/?(?:[?#].*)?""")
    private val cdn = Regex("""https://cdn\.media\.ccc\.de/[^\s\\]+""")

    fun endpoint(link: String): String? {
        val slug = page.matchEntire(link)?.groupValues?.get(1) ?: return null
        return "https://api.media.ccc.de/public/events/$slug"
    }

    suspend fun extract(link: String, get: suspend (String) -> String): Event? {
        val url = endpoint(link) ?: return null
        return parse(link, get(url))
    }

    fun parse(link: String, json: String): Event {
        val slug = requireNotNull(endpoint(link)).substringAfterLast('/')
        val root = Json.parseToJsonElement(json).jsonObject
        require(root.text("slug") == slug) { "Unexpected event" }
        val title = requireNotNull(root.text("title"))
        val recordings = root.getValue("recordings").jsonArray.mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            val url = row.text("recording_url")?.takeIf(cdn::matches) ?: return@mapNotNull null
            val mime = row.text("mime_type") ?: return@mapNotNull null
            val height = when (mime) {
                "video/mp4", "video/webm" -> (row["height"] as? JsonPrimitive)
                    ?.intOrNull?.takeIf { it > 0 } ?: return@mapNotNull null
                "audio/opus", "audio/mpeg", "audio/ogg" -> null
                else -> return@mapNotNull null
            }
            Recording(url, mime, height, row.text("language"))
        }.distinct()
        require(recordings.isNotEmpty()) { "No supported recordings" }
        return Event(title, recordings)
    }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
}
