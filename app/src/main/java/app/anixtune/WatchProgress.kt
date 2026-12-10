package app.anixtune

import org.json.JSONObject

internal data class WatchProgress(
    val releaseId: Long,
    val title: String,
    val voiceId: Long,
    val voiceName: String,
    val sourceId: Long,
    val sourceName: String,
    val episodeId: Long,
    val episodeName: String,
    val positionMs: Int = 0,
) {
    fun sameEpisode(other: WatchProgress): Boolean =
        releaseId == other.releaseId && voiceId == other.voiceId &&
            sourceId == other.sourceId && episodeId == other.episodeId

    fun encode(): String = JSONObject()
        .put("releaseId", releaseId).put("title", title)
        .put("voiceId", voiceId).put("voiceName", voiceName)
        .put("sourceId", sourceId).put("sourceName", sourceName)
        .put("episodeId", episodeId).put("episodeName", episodeName)
        .put("positionMs", positionMs)
        .toString()

    companion object {
        fun decode(raw: String?): WatchProgress? {
            if (raw == null) return null
            return runCatching {
                val json = JSONObject(raw)
                WatchProgress(
                    json.getLong("releaseId"), json.getString("title"),
                    json.getLong("voiceId"), json.getString("voiceName"),
                    json.getLong("sourceId"), json.getString("sourceName"),
                    json.getLong("episodeId"), json.getString("episodeName"),
                    json.optInt("positionMs").coerceAtLeast(0),
                )
            }.getOrNull()
        }
    }
}
