package app.anixtune

import android.content.SharedPreferences
import org.json.JSONObject

internal class AnimeWatched(private val prefs: SharedPreferences) {
    fun ids(releaseId: Long): Set<Long> =
        prefs.getStringSet("seenEpisodes_$releaseId", emptySet()).orEmpty().mapNotNull(String::toLongOrNull).toSet()

    fun set(releaseId: Long, episodeId: Long, watched: Boolean) {
        val old = ids(releaseId)
        val next = if (watched) old + episodeId else old - episodeId
        if (next != old) {
            prefs.edit().putStringSet("seenEpisodes_$releaseId", next.map(Long::toString).toSet()).apply()
        }
    }
}

internal fun firstUnwatched(episodes: List<EpisodeOption>, watched: Set<Long>): EpisodeOption? =
    episodes.filter { it.url != null && it.id !in watched }.minByOrNull(EpisodeOption::id)

internal fun scheduledEpisodeCounts(response: JSONObject): Map<Long, Int> =
    scheduleDays.flatMap { response.optJSONArray(it).releases() }
        .groupingBy { it.id }.fold(0) { count, release -> maxOf(count, release.episodes) }
