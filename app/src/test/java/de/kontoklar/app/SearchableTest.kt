package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchableTest {
    @Test fun searchTextsAreBuiltOnlyOnceSomebodySearches() {
        var built = 0
        val searchable = Searchable(listOf("Bäckerei Süd", "Atelier Sonne")) { built++; it }

        assertEquals(listOf("Bäckerei Süd", "Atelier Sonne"), searchable.matching("  "))
        assertEquals(0, built)
        assertEquals(listOf("Bäckerei Süd"), searchable.matching(" BÄCK "))
        assertEquals(emptyList<String>(), searchable.matching("xyz"))
        assertEquals(2, built)
    }
}
