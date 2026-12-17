// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The held-out sentences (heldout-dev.tsv, heldout-test.tsv) are what they say they are: the counts of the design (per language 150 typo
 * sentences, 100 correct ones, 40 with a foreign phrase), no sentence twice, the split by the hash of the row, and the shape of each kind.
 * Expected numbers come from the design of the sets, not from the files.
 */
class HeldOutFixturesTest {
    private val dev = HeldOutScore.read("src/test/resources/refine/heldout-dev.tsv")
    private val test = HeldOutScore.read("src/test/resources/refine/heldout-test.tsv")
    private val all = dev + test
    private val word = Regex(Words.PATTERN)

    private fun words(s: String) = word.findAll(s).map { it.value.lowercase() }.toList()

    @Test fun theCountsOfTheDesign() {
        for (lang in listOf("bg", "en")) {
            assertEquals(150, all.count { it.lang == lang && it.kind == "typo" }, "$lang typo")
            assertEquals(100, all.count { it.lang == lang && it.kind == "correct" }, "$lang correct")
            assertEquals(40, all.count { it.lang == lang && it.kind == "mixed" }, "$lang mixed")
        }
        assertEquals(580, all.size)
        assertEquals(all.size, all.map { it.id }.toSet().size, "ids")
        assertEquals(all.size, all.map { "${it.lang}|${it.kind}|${it.typed}" }.toSet().size, "rows")
    }

    @Test fun theSplitIsByTheHashOfTheRow() {
        fun even(r: HeldOutScore.Row) = MessageDigest.getInstance("SHA-256").digest("${r.lang}|${r.kind}|${r.typed}".toByteArray())[0].toInt() and 1 == 0
        assertTrue(dev.isNotEmpty() && dev.all { even(it) }, "dev")
        assertTrue(test.isNotEmpty() && test.none { even(it) }, "test")
        // about half each: the hash is not a way to put the easy rows on one side
        assertTrue(dev.size in 250..330, "dev ${dev.size}")
        assertEquals(580, dev.size + test.size)
    }

    @Test fun theShapeOfEachKind() {
        for (r in all) {
            assertEquals(words(r.typed).size, words(r.expected).size, r.id)
            val different = words(r.typed).zip(words(r.expected)).count { (a, b) -> a != b }
            when (r.kind) {
                "typo" -> assertTrue(different in 1..2, "${r.id}: $different typos")
                "correct" -> { assertEquals(r.typed, r.expected, r.id); assertEquals("", r.foreign, r.id) }
                "mixed" -> assertTrue(r.foreign in r.typed && r.foreign in r.expected, "${r.id}: the foreign phrase is in both")
                else -> error("kind ${r.kind}")
            }
        }
    }
}
