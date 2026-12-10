package app.anixtune

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AnimeFranchiseTest {
    @Test
    fun followsGroupPagesWhenReportedLastPageIsZero() = runBlocking {
        val paths = mutableListOf<String>()
        val details = JSONObject().put("related", JSONObject().put("id", 2588).put("name_ru", "Фрирен"))
            .put("related_releases", JSONArray().put(release(11, 2024)))
        var shown: Franchise? = null
        loadFranchise(details, 10, onPage = { shown = it }) { path ->
            paths += path
            val content = when (path) {
                "/related/2588/0" -> JSONArray().put(release(10, 2023)).put(release(11, 2024))
                "/related/2588/1" -> JSONArray().put(release(12, 2022)).put(release(13, 2026))
                else -> error(path)
            }
            JSONObject().put("content", content).put("total_count", 4).put("total_page_count", 0)
        }
        assertEquals(listOf("/related/2588/0", "/related/2588/1"), paths)
        val result = requireNotNull(shown)
        assertEquals(listOf(12L, 11L, 13L), result.items.map { it.id })
        assertEquals("Фрирен", result.name)
    }

    @Test
    fun findsGroupThroughExplicitlyLinkedRelease() = runBlocking {
        val details = JSONObject().put("related_releases", JSONArray().put(release(11, 2024)))
        var shown = emptyList<AnimeRelease>()
        loadFranchise(details, 10, onPage = { shown = it.items }) { path ->
            when (path) {
                "/release/11?extended_mode=true" -> JSONObject().put("release",
                    release(11, 2024).put("related", JSONObject().put("id", 63)))
                "/related/63/0" -> JSONObject().put("total_count", 3).put("content",
                    JSONArray().put(release(10, 2020)).put(release(11, 2024)).put(release(12, 2026)))
                else -> error(path)
            }
        }
        assertEquals(listOf(11L, 12L), shown.map { it.id })
    }

    private fun release(id: Long, year: Int) = JSONObject().put("id", id).put("title_ru", "Релиз $id").put("year", year)

    @Test
    fun keepsSeasonAndSpecialNamesVisibleOnCards() {
        assertEquals("Сезон 2", franchiseCardTitle("Фрирен 2", "Фрирен"))
        assertEquals("Магия", franchiseCardTitle("Фрирен: Магия", "Фрирен"))
        assertEquals("Судьба", franchiseCardTitle("Судьба", "Судьба"))
        assertEquals("Фриренсайт", franchiseCardTitle("Фриренсайт", "Фрирен"))
    }
}
