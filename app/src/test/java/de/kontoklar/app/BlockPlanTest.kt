package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BlockPlanTest {
    private val limit = 4

    /** Plays the rows of the database: only what [planBlocks] reports is written or removed. */
    private class Rows {
        val data = sortedMapOf<Long, List<Int>>()
        var blocks = emptyList<Block>()
        val items get() = data.values.flatten()

        fun save(new: List<Int>, limit: Int): BlockPlan {
            val next = planBlocks(items, blocks, new, limit)
            next.removed.forEach { checkNotNull(data.remove(it)) }
            next.changed.forEach { data[it.position] = new.subList(it.from, it.to) }
            blocks = next.blocks
            return next
        }
    }

    @Test fun rowsAlwaysAddUpToTheNewList() {
        val random = Random(1)
        repeat(300) {
            val rows = Rows()
            repeat(60) {
                val old = rows.items
                val at = random.nextInt(old.size + 1)
                val some = List(random.nextInt(1, 14)) { random.nextInt(5) }
                val new = when (random.nextInt(9)) {
                    0 -> some + old
                    1 -> old + some
                    2 -> old.take(at) + some + old.drop(at)
                    3 -> old.take(at) + old.drop(at + some.size)
                    4 -> old.filter { random.nextInt(6) > 0 }
                    5 -> old.map { if (random.nextInt(6) == 0) random.nextInt(5) else it }
                    6 -> old.shuffled(random)
                    7 -> if (random.nextInt(4) == 0) emptyList() else old
                    else -> old.drop(1) + some.first()
                }
                rows.save(new, limit)
                assertEquals(new, rows.items)
                assertEquals(rows.data.keys.toList(), rows.blocks.map(Block::position))
                assertEquals(rows.data.values.toList(), rows.blocks.map { new.subList(it.from, it.to) })
                assertTrue(rows.data.values.all { it.size in 1..limit })
            }
        }
    }

    @Test fun whatTheAppDoesTouchesOneOrTwoRows() {
        val rows = Rows().apply { save(List(400) { it }, limit) }
        assertEquals(100, rows.data.size)
        fun written(new: List<Int>) = rows.save(new, limit).let { it.changed.size + it.removed.size }

        assertEquals("nothing", 0, written(rows.items))
        assertEquals("change", 1, written(rows.items.map { if (it == 200) -1 else it }))
        assertEquals("two distant changes", 2, written(rows.items.map { if (it == 10 || it == 390) -it else it }))
        assertEquals("add in front", 1, written(listOf(1_000) + rows.items))
        assertEquals("add in front again", 1, written(listOf(1_001) + rows.items))
        assertEquals("add at the end", 1, written(rows.items + 1_002))
        assertEquals("add at the end again", 1, written(rows.items + 1_003))
        assertEquals("remove", 1, written(rows.items - 100))
        assertEquals("remove the last of a row", 1, written(rows.items - listOf(4, 5, 6, 7)))
        assertEquals("import", 3, written(List(12) { 2_000 + it } + rows.items))
    }
}
