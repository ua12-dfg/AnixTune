package app.anixtune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AnimeRecommendationsTest {
    private val watched = release(1, "Фэнтези")
    private val saved = release(2, "Драма")
    private val related = release(3, "Фэнтези", audience = 5)
    private val popular = release(4, "Комедия", audience = 7_000, year = "2021")
    private val recent = release(5, "Драма", audience = 30, year = "2026")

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
