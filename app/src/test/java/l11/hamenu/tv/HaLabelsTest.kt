package l11.hamenu.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HaLabelsTest {
    @Test fun otherLabelsSurvive() {
        val before = setOf("hidden", "tv_menu")
        assertEquals(setOf("hidden", "tv_menu", "fav"), HaLabels.merged(before, mapOf("fav" to true)))
        assertEquals(setOf("hidden"), HaLabels.merged(before, mapOf("tv_menu" to false, "fav" to false)))
        assertEquals(before, HaLabels.merged(before, mapOf("tv_menu" to true)))
    }

    @Test fun findsByIdThenName() {
        val labels = listOf(HaLabel("a", "b"), HaLabel("b", "TV Bedroom"))
        assertEquals("b", HaLabels.find(labels, "b")?.id)
        assertEquals("b", HaLabels.find(labels, " tv bedroom ")?.id)
        assertNull(HaLabels.find(labels, "missing"))
    }
}
