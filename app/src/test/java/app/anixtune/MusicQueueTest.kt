package app.anixtune

import moe.rukamori.archivetune.innertube.models.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicQueueTest {
    @Test
    fun playingNextMovesTheExistingTrackWithoutDuplicatingIt() {
        val queued = track("queued")
        val current = track("current")
        val other = track("other")
        val list = listOf(queued, current, other)
        assertEquals(listOf(current, queued, other), insertAfterPlaying(list, current.id, queued))
        assertEquals(list, insertAfterPlaying(list, current.id, current))
        assertEquals(listOf(other, queued, current), insertAfterPlaying(list, null, other))
    }

    private fun track(id: String) = SongItem(id, id, emptyList(), thumbnail = "")
}
