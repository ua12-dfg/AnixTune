package app.anixtune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

class AnimeRecommendationsTest {
    private val watched = release(1, "Фэнтези")
    private val saved = release(2, "Драма")
    private val related = release(3, "Фэнтези", audience = 5)
    private val popular = release(4, "Комедия", audience = 7_000, year = "2021")
    private val recent = release(5, "Драма", audience = 30, year = "2026")

    @Test
    fun scheduleStartsTodayAndShowsOnlyWatchlistedTitles() {
        val response = JSONObject("""{
            "monday":[{"id":2,"title_ru":"Понедельник"}],
            "friday":[{"id":3,"title_ru":"Пятница"},{"id":9,"title_ru":"Другой тайтл"}]
        }""")
        val days = scheduledAnime(response, setOf(2L, 3L), LocalDate.of(2026, 12, 11))
        assertEquals(listOf(LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 14)), days.map { it.date })
        assertEquals(listOf(3L, 2L), days.flatMap { it.releases }.map { it.id })
    }

    @Test
    fun playsFirstAvailableUnwatchedEpisodeInEpisodeOrder() {
        val episodes = listOf(EpisodeOption(3, "3", url = "https://example.com/three"),
            EpisodeOption(1, "1", url = "https://example.com/one"), EpisodeOption(2, "2"))
        assertEquals(3L, firstUnwatched(episodes, setOf(1))?.id)
        assertEquals(null, firstUnwatched(episodes, setOf(1, 3)))
    }

    @Test
    fun coldStartUsesPopularity() {
        val feed = AnimeFeed(popular = listOf(recent, popular, related))
        val ranked = rankAnime(feed, emptyList(), emptyList(), RecommendationOrder.Personal)
        assertEquals(listOf(4L, 5L, 3L), ranked.map { it.release.id })
        assertEquals("Сейчас смотрят", ranked.first().reason)
    }

    @Test
    fun historyAndSavedTitlesRaiseRelevantPicksAndRemoveDuplicates() {
        val feed = AnimeFeed(
            popular = listOf(watched, saved, related, popular, recent),
            seeds = listOf(AnimeSeed(watched, listOf(watched, related, saved))),
        )
        val ranked = rankAnime(feed, listOf(watched.id), listOf(saved), RecommendationOrder.Personal)
        assertEquals(listOf(3L, 5L, 4L), ranked.map { it.release.id })
        assertTrue(ranked.first().reason.contains(watched.title))
        assertTrue(ranked[1].reason.contains("драма"))
    }

    @Test
    fun explicitSortModesUseDifferentSignals() {
        val today = LocalDate.of(2026, 12, 9)
        val premiere = recent.copy(airedOn = today.minusDays(18).atStartOfDay(ZoneId.systemDefault()).toEpochSecond())
        val oldSameYear = recent.copy(id = 6, airedOn = today.minusDays(150).atStartOfDay(ZoneId.systemDefault()).toEpochSecond())
        val future = recent.copy(id = 7, airedOn = today.plusDays(2).atStartOfDay(ZoneId.systemDefault()).toEpochSecond())
        val feed = AnimeFeed(popular = listOf(recent, popular), premieres = listOf(premiere, oldSameYear, future))
        assertEquals(popular, rankAnime(feed, emptyList(), emptyList(), RecommendationOrder.Popular).first().release)
        assertEquals(listOf(premiere), rankAnime(feed, emptyList(), emptyList(), RecommendationOrder.Recent, today)
            .map { it.release })
    }

    private fun release(id: Long, genre: String, audience: Int = 0, year: String = "2020") =
        AnimeRelease(id, "Тайтл $id", "", year, "", "", setOf(genre.lowercase()), watching = audience)
}
