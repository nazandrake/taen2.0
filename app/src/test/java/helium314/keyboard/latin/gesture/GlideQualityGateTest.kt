// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.gesture

import helium314.keyboard.latin.settings.Defaults
import java.io.File
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The glide quality gate: top-1 at least 80 % for English and 85 % for Bulgarian (p95 latency at most 150 ms on the
 * reference phone is measured on the phone, not here).
 *
 * What it measures: the engine over the WHOLE word list of the bundled CC BY dictionaries (English 386 504 words, Bulgarian
 * 898 049 words, from tools/gen-glide-fixtures.sh) on generated gestures. The gate tracks these dictionaries: the figures
 * below were measured with them, and a different dictionary list has to be measured again and the gate set from that. There are no recorded swipes (the app records none, and
 * its privacy contract forbids it), so each gesture is a seeded finger model over the key geometry of the real
 * layout file (GlideTestKit.gesture): per-letter miss of 0.2 key sizes (the "typical" level of the gate), a hand
 * shift of 0.1 key, corners rounded by up to 0.35 key, a sideways bow, uneven speed, whole-pixel touch points.
 * Words are drawn uniformly from the words of probability >= 100 with at least 3 distinct keys (about 9 500 English,
 * about 10 000 Bulgarian words): rare words as often as common ones, which is harder than real use. The constants of
 * the engine were tuned on the TUNING words only (seed 7, words 0..149; the weight of the first and last touch point of 2.0.8 on words 850..2849); the
 * gate runs on the HELD-OUT words (the next 200 words) with a different gesture seed. This is synthetic data: a pass shows that the
 * engine works, not a measurement of real-finger accuracy.
 */
class GlideQualityGateTest {
    class Result(val label: String, val n: Int, val top1: Int, val top3: Int, val millis: List<Double>) {
        val top1Percent get() = 100.0 * top1 / n
        val top3Percent get() = 100.0 * top3 / n
        val p50 get() = millis.sorted()[millis.size / 2]
        val p95 get() = millis.sorted()[(millis.size * 95 / 100).coerceAtMost(millis.size - 1)]
        override fun toString() = "%-40s n=%d top1=%.1f%% top3=%.1f%% (this host: p50=%.1f ms p95=%.1f ms)".format(label, n, top1Percent, top3Percent, p50, p95)
    }

    private fun sample(words: List<Pair<String, Int>>, kb: GlideKeyboard, seed: Long, skip: Int, take: Int): List<String> {
        val ok = words.filter { (w, p) ->
            p >= 100 && w.length >= 3 && w == w.lowercase() && w.all { kb.keyOf(it) >= 0 } && w.map { kb.keyOf(it) }.distinct().size >= 3
        }.map { it.first }.distinct()
        return ok.shuffled(Random(seed)).drop(skip).take(take)
    }

    private fun run(label: String, lexicon: GlideLexicon, layout: String, wordList: List<String>, noise: Float, seed: Long): Result {
        val keys = GlideTestKit.keys(layout)
        val kb = GlideKeyboard(keys)
        val engine = GlideEngine()
        var top1 = 0
        var top3 = 0
        val millis = ArrayList<Double>()
        wordList.forEachIndexed { i, word ->
            val g = if (noise == 0f) GlideTestKit.idealGesture(word, keys) else GlideTestKit.gesture(word, keys, noise, seed * 100003 + i)
            val start = System.nanoTime()
            val result = engine.suggest(lexicon, kb, g.xs, g.ys, g.count, 3).map { it.word.lowercase() }
            millis.add((System.nanoTime() - start) / 1e6)
            if (result.firstOrNull() == word) top1++
            if (word in result) top3++
        }
        return Result(label, wordList.size, top1, top3, millis)
    }

    private class Setup(val lang: String, val layout: String, val minTop1: Double)

    // the gate: English 80 %, Bulgarian 85 % (both Bulgarian layouts: phonetic and BDS). With the shipped CC BY dictionaries the
    // decision sample measures English 84.4 %, Bulgarian (phonetic) 89.6 % and BDS 89.2 % (2.0.7, before the cost of the first and the last
    // touch point: 79.6 %, 87.4 % and 85.6 %; the gate was 79.5 % for English then, because 79.6 % is inside the noise of a 500-word sample).
    // The engine constants were chosen on 2 000 words that neither the held-out words nor this sample contain (words 850 to 2849 of the shuffled list).
    private val setups = listOf(Setup("en", "qwerty", 80.0), Setup("bg", "bulgarian", 85.0), Setup("bg", "bulgarian_bds", 85.0))

    @Test
    fun glideIsOnByDefaultExactlyWhenTheGatePasses() {
        val report = StringBuilder()
        val below = ArrayList<String>() // gate missed on the decision sample: glide must ship off
        val regressed = ArrayList<String>() // far below the gate on the held-out words: the engine got worse
        for (s in setups) {
            val words = GlideTestKit.lexiconWords(s.lang)
            val lexicon = GlideTestKit.lexicon(words)
            val kb = GlideKeyboard(GlideTestKit.keys(s.layout))
            lexicon.indexFor(kb) // the index is built when the word list is loaded, not by the first gesture
            val heldOut = sample(words, kb, 7, 150, 200)
            for (noise in listOf(0.15f, 0.2f, 0.3f)) {
                val r = run("${s.lang}/${s.layout} held-out noise $noise", lexicon, s.layout, heldOut, noise, 23)
                report.appendLine(r.toString())
                if (noise == 0.2f && r.top1Percent < s.minTop1 - 5) regressed.add("${r.label} ${r.top1Percent}")
            }
            // The gate is decided on a larger fresh sample at the gate level, 500 words
            // that neither the tuning (words 0..149) nor the held-out set (150..349) used: its sampling error is +-1.7 points
            // instead of +-3 for 200 words. With the shipped dictionaries English gives 83.5 % on the 200 held-out words and 84.4 % on these 500;
            // Bulgarian gives 92.5 % and 89.6 % (phonetic), 93.5 % and 89.2 % (BDS).
            val confirmation = run("${s.lang}/${s.layout} decision sample noise 0.2", lexicon, s.layout, sample(words, kb, 7, 350, 500), 0.2f, 29)
            report.appendLine(confirmation.toString())
            if (confirmation.top1Percent < s.minTop1) below.add("${confirmation.label} ${confirmation.top1Percent}")
        }
        File("build/glide-gate.txt").writeText(report.toString())
        println(report)
        assertTrue(regressed.isEmpty(), "top-1 more than 5 points below the gate on the held-out words: $regressed")
        // both ways: a missed gate means glide typing ships disabled by default (the user can still turn it on); a passed gate
        // means it is on by default
        if (below.isEmpty()) assertTrue(Defaults.PREF_GESTURE_INPUT, "the gate passes but glide typing is off by default")
        else assertTrue(!Defaults.PREF_GESTURE_INPUT, "gate missed ($below) but glide typing is on by default")
    }

    @Test
    fun anIdealPathOfACommonWordIsFoundInEveryLayout() {
        // no noise at all: the search must find the word among the first three (a miss there is a defect of the engine, not of
        // the finger model). The first place may go to a more probable word whose path is nearly the same (пети over пери, good
        // over god): the dictionary-probability cost does that on purpose, and a wider search does not change it
        for (s in setups) {
            val words = GlideTestKit.lexiconWords(s.lang)
            val lexicon = GlideTestKit.lexicon(words)
            val kb = GlideKeyboard(GlideTestKit.keys(s.layout))
            val r = run("${s.lang}/${s.layout} ideal", lexicon, s.layout, sample(words, kb, 7, 150, 200), 0f, 1)
            assertTrue(r.top3Percent >= 98.0, r.toString())
            assertTrue(r.top1Percent >= 90.0, r.toString())
        }
    }

    @Test
    fun aSloppierFingerDegradesGracefully() {
        // the order of the noise levels is part of the contract: more noise never gives a better top-1
        val words = GlideTestKit.lexiconWords("en")
        val lexicon = GlideTestKit.lexicon(words)
        val kb = GlideKeyboard(GlideTestKit.keys("qwerty"))
        val heldOut = sample(words, kb, 7, 150, 200)
        val levels = listOf(0f, 0.15f, 0.3f, 0.5f).map { run("en noise $it", lexicon, "qwerty", heldOut, it, 23).top1Percent }
        assertTrue(levels.zipWithNext().all { (a, b) -> a >= b }, levels.toString())
    }
}
