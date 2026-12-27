package app.pureiptv.core.data.library

import app.pureiptv.core.data.db.GroupCount
import app.pureiptv.core.data.db.RegionGenreCount
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LiveRegionsTest {
    private val live = LiveRegions(
        listOf(
            RegionGenreCount("", "news", 1),
            RegionGenreCount("DE", "news", 4),
            RegionGenreCount("SE", "news", 2),
            RegionGenreCount("SE", "sports", 7),
        ),
    )

    @Test
    fun `regions count all their genres and come biggest first`() {
        assertThat(live.regions).containsExactly(GroupCount("SE", 9), GroupCount("DE", 4), GroupCount("", 1)).inOrder()
    }

    @Test
    fun `genres are only the region's own, biggest first`() {
        assertThat(live.genres("SE")).containsExactly(GroupCount("sports", 7), GroupCount("news", 2)).inOrder()
        assertThat(live.genres("DE")).containsExactly(GroupCount("news", 4))
    }

    @Test
    fun `an unknown region has no genres`() {
        assertThat(live.genres("XX")).isEmpty()
    }
}
