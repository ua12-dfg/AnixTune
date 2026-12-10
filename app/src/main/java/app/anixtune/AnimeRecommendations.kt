package app.anixtune

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class RecommendationOrder(val label: String) {
    Personal("Для тебя"), Popular("Популярное"), Recent("Свежее"),
}

internal data class AnimeSeed(val release: AnimeRelease, val candidates: List<AnimeRelease>)

internal data class AnimeFeed(
    val popular: List<AnimeRelease> = emptyList(),
    val seeds: List<AnimeSeed> = emptyList(),
    val updatedAt: Long = 0,
    val premieres: List<AnimeRelease> = emptyList(),
    val premieresAt: Long = 0,
) {
    fun isFresh(seedIds: List<Long>): Boolean =
        popular.isNotEmpty() && seedIds == seeds.map { it.release.id } &&
            System.currentTimeMillis() - updatedAt in 0 until 1_800_000L &&
            System.currentTimeMillis() - premieresAt in 0 until 1_800_000L
}

internal data class AnimeRecommendation(val release: AnimeRelease, val reason: String)

internal fun rankAnime(
    feed: AnimeFeed,
    watchedIds: List<Long>,
    saved: List<AnimeRelease>,
    order: RecommendationOrder,
    today: LocalDate = LocalDate.now(),
): List<AnimeRecommendation> {
    val excluded = (watchedIds + saved.map { it.id }).toHashSet()
    val preferences = mutableMapOf<String, Double>()
    val seedReleases = feed.seeds.associateBy { it.release.id }
    val watchedWeights = watchedIds.withIndex().associate { it.value to (6.0 / (it.index + 1)) }
    val savedIds = saved.map { it.id }.toHashSet()

    fun recordGenres(release: AnimeRelease, weight: Double) {
        release.genres.forEach { genre ->
            preferences[genre] = (preferences[genre] ?: 0.0) + weight
        }
    }

    watchedWeights.forEach { (id, weight) ->
        seedReleases[id]?.release?.let { recordGenres(it, weight) }
    }
    saved.asReversed().take(12).forEach { release ->
        recordGenres(release.takeIf { it.genres.isNotEmpty() } ?: seedReleases[release.id]?.release ?: release, 2.0)
    }

    val general = feed.popular.filterNot { it.id in excluded }
    if (order == RecommendationOrder.Popular) {
        return general.sortedByDescending(::popularity).take(16)
            .map { AnimeRecommendation(it, "Сейчас смотрят") }
    }
    if (order == RecommendationOrder.Recent) {
        val cutoff = today.minusDays(89)
        val formatter = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))
        return (feed.premieres + general).distinctBy { it.id }.filterNot { it.id in excluded }
            .mapNotNull { release ->
                val date = release.airedOn.takeIf { it > 0 }?.let {
                    Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()).toLocalDate()
                }
                if (date != null && date in cutoff..today) date to release else null
            }.sortedWith(compareByDescending<Pair<LocalDate, AnimeRelease>> { it.first }
                .thenByDescending { popularity(it.second) }).take(20)
            .map { (date, release) -> AnimeRecommendation(release, "Премьера · ${formatter.format(date)}") }
    }

    val activeSeeds = feed.seeds.filter { it.release.id in excluded }
    val directMatches = mutableMapOf<Long, Pair<Double, String>>()
    activeSeeds.forEach { seed ->
        val weight = (watchedWeights[seed.release.id] ?: 0.0) + if (seed.release.id in savedIds) 2.0 else 0.0
        seed.candidates.forEachIndexed { index, candidate ->
            val score = (4 + weight) / (1 + index * .12)
            if (score > (directMatches[candidate.id]?.first ?: 0.0)) {
                directMatches[candidate.id] = score to seed.release.title
            }
        }
    }

    return (general + activeSeeds.flatMap { it.candidates })
        .distinctBy { it.id }.filterNot { it.id in excluded }
        .map { release ->
            val strongestGenre = release.genres.maxByOrNull { preferences[it] ?: 0.0 }
                ?.takeIf { it in preferences }
            val genreScore = release.genres.sumOf { preferences[it] ?: 0.0 } /
                release.genres.size.coerceAtLeast(1)
            val direct = directMatches[release.id]
            val score = popularity(release) * .22 + genreScore + (direct?.first ?: 0.0)
            val reason = when {
                direct != null -> "Похоже на «${direct.second}»"
                strongestGenre != null -> "По твоим жанрам · $strongestGenre"
                else -> "Сейчас смотрят"
            }
            score to AnimeRecommendation(release, reason)
        }.sortedByDescending { it.first }.take(16).map { it.second }
}

private fun popularity(release: AnimeRelease): Double =
    ln(1.0 + release.watching.coerceAtLeast(0)) + .2 * ln(1.0 + release.votes.coerceAtLeast(0))

internal suspend fun loadAnimeFeed(seedIds: List<Long>, previous: AnimeFeed): AnimeFeed = coroutineScope {
    val today = LocalDate.now()
    val premieresRequests = (0..1).map { page ->
        async(Dispatchers.IO) {
            catalogResult {
                requestAnixart("/filter/$page", JSONObject()
                    .put("start_year", today.minusDays(89).year).put("end_year", today.year)).animeReleases()
            }
        }
    }
    val popularRequests = (0..1).map { page ->
        async(Dispatchers.IO) { catalogResult { requestAnixart("/discover/watching/$page").animeReleases() } }
    }
    val seedRequests = seedIds.map { id ->
        async(Dispatchers.IO) {
            catalogResult {
                val release = requestAnixart("/release/$id").getJSONObject("release")
                val candidates = (release.optJSONArray("recommended_releases").releases() +
                    release.optJSONArray("related_releases").releases()).distinctBy { it.id }.take(20)
                AnimeSeed(release.toRelease(), candidates)
            } ?: previous.seeds.firstOrNull { it.release.id == id }
        }
    }
    val popularPages = popularRequests.awaitAll()
    val seeds = seedRequests.awaitAll().filterNotNull()
    val premierePages = premieresRequests.awaitAll()
    if (popularPages.all { it == null } && premierePages.all { it == null } && seeds.isEmpty()) error("Каталог недоступен")
    val complete = popularPages.all { it != null }
    val fresh = popularPages.filterNotNull().flatten()
    val premieresComplete = premierePages.all { it != null }
    AnimeFeed(
        popular = (fresh + if (complete) emptyList() else previous.popular).distinctBy { it.id }.take(50),
        seeds = seeds,
        updatedAt = if (complete) System.currentTimeMillis() else previous.updatedAt,
        premieres = (premierePages.filterNotNull().flatten() +
            if (premieresComplete) emptyList() else previous.premieres).distinctBy { it.id }.take(50),
        premieresAt = if (premieresComplete) System.currentTimeMillis() else previous.premieresAt,
    )
}

private inline fun <T> catalogResult(load: () -> T): T? = try {
    load()
} catch (failure: CancellationException) {
    throw failure
} catch (_: Exception) {
    null
}

internal class AnimeFeedCache(context: Context) {
    private val prefs = context.getSharedPreferences("animeFeed", Context.MODE_PRIVATE)

    fun load(): AnimeFeed = runCatching {
        val data = JSONObject(prefs.getString("snapshot", "{}").orEmpty())
        val seeds = data.optJSONArray("seeds") ?: JSONArray()
        AnimeFeed(
            data.optJSONArray("popular").releases(),
            (0 until seeds.length()).map { index ->
                val seed = seeds.getJSONObject(index)
                AnimeSeed(seed.getJSONObject("release").toRelease(), seed.optJSONArray("candidates").releases())
            },
            data.optLong("updatedAt"),
            data.optJSONArray("premieres").releases(),
            data.optLong("premieresAt"),
        )
    }.getOrDefault(AnimeFeed())

    fun save(feed: AnimeFeed) {
        val data = JSONObject()
            .put("updatedAt", feed.updatedAt)
            .put("premieresAt", feed.premieresAt)
            .put("premieres", JSONArray(feed.premieres.map { it.encode() }))
            .put("popular", JSONArray(feed.popular.map { it.encode() }))
            .put("seeds", JSONArray(feed.seeds.map { seed ->
                JSONObject().put("release", seed.release.encode())
                    .put("candidates", JSONArray(seed.candidates.map { it.encode() }))
            }))
        prefs.edit().putString("snapshot", data.toString()).apply()
    }
}
