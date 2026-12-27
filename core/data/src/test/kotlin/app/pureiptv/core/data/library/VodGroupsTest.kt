package app.pureiptv.core.data.library

import app.pureiptv.core.data.db.GroupCount
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class VodGroupsTest {
    private val drama = VodGroup.Category(1, "SE | Drama", null, 20)
    private val action = VodGroup.Category(2, "EN | Action", null, 30)
    private val mixed = VodGroup.Category(3, "New films", null, 5)
    private val groups = VodGroups(
        shelves = listOf(VodGroup.Favorites, VodGroup.RecentlyAdded, VodGroup.All),
        categories = listOf(VodGroups.Entry("sv", drama), VodGroups.Entry("en", action), VodGroups.Entry(NO_LANGUAGE, mixed)),
    )
    private val languages = listOf(GroupCount("en", 31), GroupCount("sv", 22), GroupCount(NO_LANGUAGE, 5))

    @Test
    fun `all languages shows the shelves and every category`() {
        assertThat(groups.of(null, languages))
            .containsExactly(VodGroup.Favorites, VodGroup.RecentlyAdded, VodGroup.All, drama, action, mixed).inOrder()
    }

    @Test
    fun `a language starts with all its titles, then only its own categories`() {
        assertThat(groups.of("sv", languages)).containsExactly(VodGroup.Language("sv", 22), drama).inOrder()
        assertThat(groups.of("en", languages)).containsExactly(VodGroup.Language("en", 31), action).inOrder()
    }

    @Test
    fun `not stated is a language of its own`() {
        assertThat(groups.of(NO_LANGUAGE, languages)).containsExactly(VodGroup.Language(NO_LANGUAGE, 5), mixed).inOrder()
    }

    @Test
    fun `a language no category is in still lists its titles`() {
        assertThat(groups.of("de", languages + GroupCount("de", 12))).containsExactly(VodGroup.Language("de", 12))
    }
}
