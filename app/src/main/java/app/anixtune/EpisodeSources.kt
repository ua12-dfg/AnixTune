package app.anixtune

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder

internal data class LibriaEpisode(val releaseId: Long, val ordinal: Double)

internal fun libriaEpisode(source: String): LibriaEpisode? {
    val uri = runCatching { URI(source) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host != "anixart.libria.fun" ||
        uri.userInfo != null || uri.path != "/public/iframe.php") return null
    val params = uri.rawQuery.orEmpty().split('&').associate { entry ->
        entry.substringBefore('=') to URLDecoder.decode(entry.substringAfter('=', ""), "UTF-8")
    }
    val id = params["id"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    val ordinal = params["ep"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
    return LibriaEpisode(id, ordinal)
}

internal fun loadLibriaStreams(episode: LibriaEpisode): List<String> {
    val url = URI("https://anilibria.top/api/v1/anime/releases/${episode.releaseId}").toURL()
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 7_000
        connection.readTimeout = 9_000
        connection.setRequestProperty("Accept", "application/json")
        val release = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        val episodes = release.getJSONArray("episodes")
        for (index in 0 until episodes.length()) {
            val item = episodes.optJSONObject(index) ?: continue
            if (item.optDouble("ordinal") != episode.ordinal) continue
            return listOf("hls_720", "hls_480", "hls_1080")
                .map { item.string(it) }.filter(::isVideoLink).distinct()
        }
        return emptyList()
    } finally {
        connection.disconnect()
    }
}
