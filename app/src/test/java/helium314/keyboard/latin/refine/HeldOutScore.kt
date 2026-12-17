// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import java.io.File

/**
 * The scoring of the held-out evaluation (src/test/resources/refine/heldout-dev.tsv, heldout-test.tsv): sentences written for the measurement, none of
 * them taken from the 60 + 24 sentences the rules were designed on. Columns: id, language, kind, typed text, expected text, foreign phrase.
 * Kinds: "typo" (one or two typos, the expected text is the right sentence), "correct" (nothing may change), "mixed" (a foreign phrase inside the
 * sentence that must come out exactly as typed). The expected values were written by hand from the language. The split into dev and test is by the
 * hash of the row: the rule is tuned on dev, test is read once.
 *
 * A word is compared by its letters in lower case (capitals and marks are a matter of the sentence). Per word of a typed sentence:
 *  - it differs from the expected word: FIXED when the output is the expected word, MISSED when it stayed, WRONG when it became another word;
 *  - it equals the expected word: BROKEN when the output differs.
 * Replacements are the words whose letters changed (fixed + wrong + broken); the wrong share is (wrong + broken) / replacements.
 */
internal object HeldOutScore {
    class Row(val id: String, val lang: String, val kind: String, val typed: String, val expected: String, val foreign: String)

    class Tally {
        var fixed = 0; var missed = 0; var wrong = 0; var broken = 0
        var better = 0; var same = 0; var worse = 0
        var correctRows = 0; var correctKept = 0
        var mixedRows = 0; var mixedDamaged = 0
        var typoRows = 0; var exact = 0
        val replacements get() = fixed + wrong + broken
        val needed get() = fixed + missed + wrong
        val wrongShare get() = if (replacements == 0) 0.0 else (wrong + broken).toDouble() / replacements
        val recall get() = if (needed == 0) 1.0 else fixed.toDouble() / needed
        val keptShare get() = if (correctRows == 0) 1.0 else correctKept.toDouble() / correctRows
        val damagedShare get() = if (mixedRows == 0) 0.0 else mixedDamaged.toDouble() / mixedRows
        fun line(): String = "fixed=$fixed missed=$missed wrong=$wrong broken=$broken replacements=$replacements wrongShare=%.2f%% recall=%.1f%% " .format(wrongShare * 100, recall * 100) +
            "sentences better/same/worse=$better/$same/$worse exact=$exact/$typoRows correctKept=$correctKept/$correctRows (%.1f%%) mixedDamaged=$mixedDamaged/$mixedRows (%.1f%%)".format(keptShare * 100, damagedShare * 100)
    }

    fun read(path: String): List<Row> = File(path).readLines().drop(1).filter { it.isNotBlank() }.map { it.split('\t') }
        .map { Row(it[0], it[1], it[2], it[3], it[4], it.getOrElse(5) { "" }) }

    private val WORD = Regex(Words.PATTERN)

    private fun words(s: String): List<String> = WORD.findAll(s).map { it.value.lowercase().replace('’', '\'') }.toList()

    fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /** Scores [output] for [row] into [t]; returns the words that were replaced (typed -> output, with the label) for the report. */
    fun score(row: Row, output: String, t: Tally): List<String> {
        val typed = words(row.typed)
        val expected = words(row.expected)
        val out = words(output)
        val notes = ArrayList<String>()
        if (typed.size == expected.size && typed.size == out.size) {
            for (i in typed.indices) {
                val needed = typed[i] != expected[i]
                when {
                    needed && out[i] == expected[i] -> { t.fixed++; notes.add("FIXED ${typed[i]}>${out[i]}") }
                    needed && out[i] == typed[i] -> { t.missed++; notes.add("MISSED ${typed[i]} (${expected[i]})") }
                    needed -> { t.wrong++; notes.add("WRONG ${typed[i]}>${out[i]} (${expected[i]})") }
                    out[i] != typed[i] -> { t.broken++; notes.add("BROKEN ${typed[i]}>${out[i]}") }
                }
            }
        } else notes.add("WORD COUNT ${typed.size}/${expected.size}/${out.size}")
        when (row.kind) {
            "typo" -> {
                t.typoRows++
                val before = lev(row.typed, row.expected)
                val after = lev(output, row.expected)
                if (after < before) t.better++ else if (after == before) t.same++ else t.worse++
                if (output == row.expected) t.exact++
            }
            "correct" -> { t.correctRows++; if (output == row.typed) t.correctKept++ }
            "mixed" -> {
                t.mixedRows++
                if (row.foreign !in output) t.mixedDamaged++
                val before = lev(row.typed, row.expected)
                val after = lev(output, row.expected)
                if (after < before) t.better++ else if (after == before) t.same++ else t.worse++
            }
        }
        return notes
    }
}
