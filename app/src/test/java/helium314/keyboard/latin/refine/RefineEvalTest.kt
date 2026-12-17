// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import android.os.Looper
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.event.Event
import helium314.keyboard.latin.HostEngine
import helium314.keyboard.latin.HostEngineTestRunner
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.ShadowRealKeyboardSwitcher
import helium314.keyboard.latin.TypingKit
import helium314.keyboard.latin.common.Constants
import org.junit.Assume
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Refine on the real dictionaries and the real engine (tools/typing-test.sh --refine <out file>; skipped in the ordinary unit run): the 60 test
 * sentences (30 Bulgarian, 30 English, with the errors a person makes) and the 24 correct sentences with names, brands and borrowed words that the
 * dictionaries lack (src/test/resources/refine/cases.tsv: id, language, typed text, expected text). A sentence is "better" when the output is
 * nearer to the expected text (Levenshtein distance over characters) than the typed text, "worse" when it is further. Expected values: the
 * Bulgarian rows must all be better or equal and 28 better, the English 27 better (the measured design of the evaluation), no row worse, and no
 * correct sentence changed at all.
 */
@RunWith(HostEngineTestRunner::class)
@Config(qualifiers = "w360dp-h640dp-port-xxhdpi", shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowRealKeyboardSwitcher::class,
])
class RefineEvalTest {
    init { HostEngine.load() }
    private val kit = TypingKit(Robolectric.setupService(LatinIME::class.java))

    private class Row(val id: String, val lang: String, val input: String, val expected: String)

    private fun rows(): List<Row> = File("src/test/resources/refine/cases.tsv").readLines().drop(1).filter { it.isNotBlank() }
        .map { it.split('\t') }.map { Row(it[0], it[1], it[2], it[3]) }

    private fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    @Test fun theSentencesOfTheEvaluation() {
        val report = ArrayList<String>()
        val counts = HashMap<String, IntArray>() // language -> better, same, worse
        val unchanged = ArrayList<String>()
        for (lang in listOf("bg", "en")) {
            kit.start(if (lang == "bg") "bg" else "en_US")
            val lexicon = FacilitatorLexicon(kit.facilitator, null)
            val started = System.nanoTime()
            var n = 0
            for (r in rows().filter { it.lang == lang }) {
                val out = Refine.refine(r.input, lang, true, true, lexicon, clock = { 0L }) // a fixed clock: a slow machine cannot cut the evaluation short
                n++
                if (r.id.startsWith("n")) {
                    if (out != r.input) unchanged.add("${r.id}: $out")
                    report.add("${r.id}\t${if (out == r.input) "kept" else "CHANGED"}\t${r.input}\t$out")
                } else {
                    val before = lev(r.input, r.expected)
                    val after = lev(out, r.expected)
                    val c = counts.getOrPut(lang) { IntArray(3) }
                    c[if (after < before) 0 else if (after == before) 1 else 2]++
                    report.add("${r.id}\t${if (after < before) "better" else if (after == before) "same" else "WORSE"}\t${r.input}\t$out\t${r.expected}")
                }
            }
            report.add("TIME $lang ${(System.nanoTime() - started) / 1_000_000} ms for $n sentences")
        }
        for ((lang, c) in counts) report.add("EVAL $lang better/same/worse ${c[0]}/${c[1]}/${c[2]}")
        System.getProperty("taen.refineEval")?.let { File(it).writeText(report.joinToString("\n") + "\n") }
        report.filter { it.startsWith("EVAL") || it.startsWith("TIME") }.forEach { println(it) }
        assertEquals(emptyList(), unchanged, "correct sentences must come out as typed")
        assertEquals(0, counts.getValue("bg")[2], "bg worse")
        assertEquals(0, counts.getValue("en")[2], "en worse")
        assertTrue(counts.getValue("bg")[0] >= 28, "bg better ${counts.getValue("bg")[0]}")
        assertTrue(counts.getValue("en")[0] >= 27, "en better ${counts.getValue("en")[0]}")
    }

    /** The key itself on the real dictionaries: a typo is fixed, the sentence gets its capital and its mark, and it is ONE edit of the field. */
    @Test fun theKeyOnTheRealDictionary() {
        kit.start("en_US")
        ShadowRealKeyboardSwitcher.toasts.clear()
        val typed = "do you want to grab lunch tomorow"
        ShadowInputMethodService.text = typed
        ShadowInputMethodService.selectionStart = typed.length
        ShadowInputMethodService.selectionEnd = typed.length
        ShadowInputMethodService.composingStart = -1
        ShadowInputMethodService.composingEnd = -1
        val ei = EditorInfo().apply {
            inputType = ShadowInputMethodService.currentInputType
            imeOptions = ShadowInputMethodService.currentImeOptions
        }
        kit.ime.mHandler.onStartInput(ei, false)
        kit.ime.mHandler.onStartInputView(ei, false)
        shadowOf(Looper.getMainLooper()).idle()
        ShadowInputMethodService.textChanges.clear()
        kit.ime.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.REFINE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList(), ShadowRealKeyboardSwitcher.toasts, "the key found something to change")
        assertEquals("Do you want to grab lunch tomorrow?", ShadowInputMethodService.text)
        assertEquals(listOf("commitText"), ShadowInputMethodService.textChanges) // one edit of the field
    }
}
