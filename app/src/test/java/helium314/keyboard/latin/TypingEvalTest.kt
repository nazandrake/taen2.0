// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.Assume
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random
import kotlin.test.Test

/**
 * The typing evaluation of tools/typing-test.sh --eval: the device path of [TypingKit] (Mi A1 display, Bulgarian phonetic and BDS, English
 * QWERTY, a field with auto-correction and no learning, each word in a new field, committed with the space key).
 *
 * Word lists: src/test/resources/typing/everyday-{bg,en}.txt (150 words each, see the files), or the words (3+ letters) of the texts given
 * with -Ptaen.typingText=<lang>:<file>[;<lang>:<file>] (one sentence per line, optionally after a tab: a held-out set). For every word:
 *  - valid: the word typed right; counts whether it stays (no over-correction),
 *  - й-as-и (Bulgarian): the last й of the word typed as и; и-as-й: for a word without й, the last и typed as й,
 *  - adjacent: one letter typed on a key next to it ([TypingKit.neighbours]; position and key from a seeded random choice),
 *  - space-left-out (the everyday lists only): the two words of each line of src/test/resources/typing/joined-<lang>.txt typed without
 *    the space between them; counts whether they come out as the two words,
 * each with taps at the key centres and with a Gaussian tap offset of 0.15 key widths and heights (seeded). A typo counts as fixed when
 * the field holds exactly the intended word and the space; "split" is a commit with a space inside. A typo that is itself a word of the
 * dictionaries is kept by design (the typed word is valid): the EVAL lines also count the typos that are not words ("non-word").
 * With -Ptaen.typingNext=<lang>:<file>[;<lang>:<file>] (one sentence per line, optionally after a tab), also the next word: for every two consecutive words of
 * a sentence (letters only, as tools/dict_eval/dict_eval.py counts them), the first is typed with a space in a new field and the next word
 * counts when it is among the first three words the strip offers.
 * Output: one line per case and EVAL summary lines, written to -Ptaen.typingEval=<file> and printed.
 */
@RunWith(HostEngineTestRunner::class)
@Config(qualifiers = "w360dp-h640dp-port-xxhdpi", shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowRealKeyboardSwitcher::class,
])
class TypingEvalTest {
    init { HostEngine.load() }
    private val kit = TypingKit(Robolectric.setupService(LatinIME::class.java))

    private class Case(val set: String, val word: String, val typed: String)

    private fun words(lang: String): Pair<String, List<String>> {
        val text = System.getProperty("taen.typingText")
        if (text != null) {
            val path = specs(text)[lang] ?: return "text" to emptyList()
            val ws = File(path).readLines().map { it.substringAfter('\t') }
                .flatMap { Regex("\\p{L}+").findAll(it.lowercase()).map { m -> m.value }.toList() }
                .filter { it.length >= 3 }.distinct()
            return "text ${File(path).name}" to ws
        }
        return "everyday" to File("src/test/resources/typing/everyday-$lang.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
    }

    private fun cases(lang: String, words: List<String>): List<Case> {
        val out = ArrayList<Case>()
        for (w in words) {
            out.add(Case("valid", w, w))
            if (lang == "bg") {
                val j = w.lastIndexOf('й')
                val i = w.lastIndexOf('и')
                when {
                    j >= 0 -> out.add(Case("й-as-и", w, w.substring(0, j) + 'и' + w.substring(j + 1)))
                    i >= 0 -> out.add(Case("и-as-й", w, w.substring(0, i) + 'й' + w.substring(i + 1)))
                }
            }
            val rnd = Random(610L + w.hashCode())
            val positions = w.indices.filter { kit.neighbours(w[it]).isNotEmpty() }
            if (positions.isEmpty()) continue
            val p = positions[rnd.nextInt(positions.size)]
            val near = kit.neighbours(w[p])
            out.add(Case("adjacent", w, w.substring(0, p) + near[rnd.nextInt(near.size)] + w.substring(p + 1)))
        }
        return out
    }

    /** "bg:<file>;en:<file>" -> language -> file */
    private fun specs(value: String): Map<String, String> =
        value.split(";").filter { it.isNotBlank() }.associate { it.substringBefore(":") to it.substringAfter(":") }

    private fun joined(lang: String): List<Case> =
        if (System.getProperty("taen.typingText") != null) emptyList()
        else File("src/test/resources/typing/joined-$lang.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .map { Case("space-left-out", it, it.replace(" ", "")) }

    @Test fun evaluate() {
        val outPath = System.getProperty("taen.typingEval")
        Assume.assumeTrue("no -Ptaen.typingEval=<file>", outPath != null)
        // bg: Bulgarian phonetic, bg-bds: Bulgarian BDS (same words and dictionary), en: English QWERTY
        val langs = System.getProperty("taen.typingLangs")?.split(",")?.filter { it.isNotBlank() && it != "none" } ?: listOf("bg", "bg-bds", "en")
        val lines = ArrayList<String>()
        val summary = ArrayList<String>()
        for (keyboard in langs) {
            val lang = keyboard.substringBefore("-")
            when (keyboard) {
                "en" -> kit.start("en_US")
                "bg-bds" -> kit.start("bg", "bulgarian_bds")
                else -> kit.start(lang)
            }
            val (source, ws) = words(lang)
            val cs = cases(lang, ws) + joined(lang)
            for ((noiseName, noise) in listOf("centre" to 0.0, "noise0.15" to 0.15)) {
                val rnd = Random(29)
                val counts = LinkedHashMap<String, IntArray>() // set -> [n, intended, typed kept, split, other, non-word n, non-word intended]
                for (c in cs) {
                    val isWord = c.typed == c.word || kit.facilitator.isValidSpellingWord(c.typed)
                    val got = kit.commit(c.typed, rnd, noise)
                    val word = got.trimEnd()
                    val r = counts.getOrPut(c.set) { IntArray(7) }
                    r[0]++
                    if (!isWord) {
                        r[5]++
                        if (got == "${c.word} ") r[6]++
                    }
                    val kind = when {
                        got == "${c.word} " -> { r[1]++; "intended" }
                        word == c.typed -> { r[2]++; "kept-typed" }
                        word.contains(' ') -> { r[3]++; "split" }
                        else -> { r[4]++; "other" }
                    }
                    lines.add("$keyboard\t$noiseName\t${c.set}\t${c.word}\t${c.typed}\t$word\t$kind${if (isWord && c.set != "valid") "\ttypo-is-a-word" else ""}")
                }
                for ((set, r) in counts) {
                    val pct = 100.0 * r[1] / r[0]
                    val nonWord = if (set == "valid") "" else " | non-word n=${r[5]} intended=${r[6]} (%.1f %%)".format(100.0 * r[6] / maxOf(1, r[5]))
                    summary.add("EVAL $keyboard $source $noiseName $set n=${r[0]} intended=${r[1]} (%.1f %%) kept-typed=${r[2]} split=${r[3]} other=${r[4]}".format(pct) + nonWord)
                }
            }
        }
        for ((lang, path) in specs(System.getProperty("taen.typingNext") ?: "")) {
            kit.start(if (lang == "en") "en_US" else lang)
            var n = 0
            var hits = 0
            for (line in File(path).readLines()) {
                val words = Regex("[\\p{L}\\p{M}]+").findAll(line.substringAfter('\t').lowercase()).map { it.value }.toList()
                for ((previous, next) in words.zipWithNext()) {
                    val offered = kit.predictions(previous).take(3).map { it.lowercase() }
                    n++
                    if (next in offered) hits++
                    lines.add("$lang\tnext-word\t$previous\t$next\t${offered.joinToString(" ")}\t${if (next in offered) "hit" else "miss"}")
                }
            }
            summary.add("EVAL $lang next-word ${File(path).name} contexts=$n top3=$hits (%.1f %%)".format(100.0 * hits / maxOf(1, n)))
        }
        val text = (summary + "" + lines).joinToString("\n") + "\n"
        File(outPath!!).writeText(text)
        println(summary.joinToString("\n"))
    }
}
