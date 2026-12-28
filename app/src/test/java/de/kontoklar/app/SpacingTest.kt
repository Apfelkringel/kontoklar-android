package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpacingTest {
    /** 1 dp is a line, not a distance. */
    private val ownStep = """\b(?![01]\.dp)\d+\.dp"""
    private val ownDistance = Regex("""(padding|PaddingValues|spacedBy)\(([^()]|\([^()]*\))*?$ownStep|Spacer\([^;{}\n]*?$ownStep""")

    @Test fun ownDistancesAreFound() {
        listOf("padding(10.dp)", "padding(\n  top = 8.dp\n)", "padding(if (wide) 16.dp else 0.dp)", "spacedBy(9.dp)", "Spacer(modifier = Modifier.fillMaxWidth().height(10.dp))")
            .forEach { assertTrue(it, ownDistance.containsMatchIn(it)) }
        listOf("padding(Space.Near)", "spacedBy(1.dp)", "PaddingValues(0.dp)", "padding(padding).size(48.dp)", "Spacer(Modifier.width(Space.Near)); Icon(Modifier.size(32.dp))")
            .forEach { assertFalse(it, ownDistance.containsMatchIn(it)) }
    }

    @Test fun everyDistanceComesFromSpace() {
        val sources = File("src/main/java").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty())

        val found = sources.flatMap { file -> ownDistance.findAll(file.readText()).map { "${file.name}: ${it.value}" } }

        assertEquals("Use a step of Space instead", emptyList<String>(), found)
    }
}
