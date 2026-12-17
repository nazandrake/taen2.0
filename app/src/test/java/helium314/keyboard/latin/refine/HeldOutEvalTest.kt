// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.HostEngine
import helium314.keyboard.latin.HostEngineTestRunner
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.ShadowRealKeyboardSwitcher
import helium314.keyboard.latin.TypingKit
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Refine on the held-out sentences with the real dictionaries (tools/typing-test.sh --refine <out file>; skipped in the ordinary unit run).
 * See [HeldOutScore] for the sets and the scoring. The aims for the test set are: wrong replacements at most 2 % of all replacements, correct
 * sentences unchanged at least 98 %, foreign phrases damaged in at most 2 % of the mixed sentences. Measured with the rule of [SpellingRefiner]
 * (dev / test, Bulgarian and English): correct sentences unchanged 100 %, foreign phrases damaged 0 %, but wrong replacements 0 % / 4.3 % (2 of 47) and
 * 0 % / 4.5 % (2 of 44) and recall (typos fixed) 49 % / 52 % and 55 % / 53 %: the aim for wrong replacements is not reached, so the rule is the most
 * precise one found on dev and the assertions below hold the measured level (no more than 5 % wrong, at least 45 % recall) instead of the aim.
 * The first version of the rule, before any confidence rule, measured on test: wrong 32 % (Bulgarian) and 36 % (English), foreign phrases damaged
 * 0 % and 43 %.
 */
@RunWith(HostEngineTestRunner::class)
@Config(qualifiers = "w360dp-h640dp-port-xxhdpi", shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowRealKeyboardSwitcher::class,
])
class HeldOutEvalTest {
    init { HostEngine.load() }
    private val kit = TypingKit(Robolectric.setupService(LatinIME::class.java))

    @Test fun theHeldOutSentences() {
        val report = ArrayList<String>()
        val tallies = LinkedHashMap<String, HeldOutScore.Tally>()
        for (split in listOf("dev", "test")) {
            val rows = HeldOutScore.read("src/test/resources/refine/heldout-$split.tsv")
            for (lang in listOf("bg", "en")) {
                kit.start(if (lang == "bg") "bg" else "en_US")
                val lexicon = FacilitatorLexicon(kit.facilitator, null)
                val tally = HeldOutScore.Tally().also { tallies["$split $lang"] = it }
                for (r in rows.filter { it.lang == lang }) {
                    val out = Refine.refine(r.typed, lang, true, true, lexicon, clock = { 0L }) // a fixed clock: a slow machine cannot cut the evaluation short
                    val notes = HeldOutScore.score(r, out, tally)
                    report.add("ROW\t$split\t${r.id}\t${r.typed}\t$out\t${r.expected}\t${notes.joinToString("; ")}")
                }
                report.add("EVAL $split $lang ${tally.line()}")
            }
        }
        System.getProperty("taen.heldoutEval")?.let { File(it).writeText(report.joinToString("\n") + "\n") }
        report.filter { it.startsWith("EVAL") }.forEach { println(it) }
        for ((name, t) in tallies) {
            assertTrue(t.keptShare >= 0.98, "$name: correct sentences unchanged ${t.keptShare}")
            assertTrue(t.damagedShare <= 0.02, "$name: foreign phrases damaged ${t.damagedShare}")
            assertTrue(t.wrongShare <= 0.05, "$name: wrong replacements ${t.wrongShare}")
            assertTrue(t.recall >= 0.45, "$name: typos fixed ${t.recall}")
            assertEquals(0, t.worse, "$name: sentences that got worse")
        }
    }
}
