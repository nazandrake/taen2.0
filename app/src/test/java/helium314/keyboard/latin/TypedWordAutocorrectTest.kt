// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a word typed key by key on the phone becomes after the space: taps at the centres of the keys of the real keyboard (Mi A1
 * display, 1080x1920 at 480 dpi) through LatinIME, InputLogic, Suggest and the bundled dictionaries in the real engine, into a field
 * with auto-correction that asks for no learning ([TypingKit]). Needs the host build of the engine: tools/typing-test.sh. One test
 * method: each method would start another keyboard service in the same process, which the background work of the first one disturbs.
 */
@RunWith(HostEngineTestRunner::class)
@Config(qualifiers = "w360dp-h640dp-port-xxhdpi", shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowRealKeyboardSwitcher::class,
])
class TypedWordAutocorrectTest {
    init { HostEngine.load() }
    private val kit = TypingKit(Robolectric.setupService(LatinIME::class.java))

    /** typed word -> the text the field must hold after the space */
    private val bulgarian = listOf(
        // words typed right stay, also the и and й forms that are both words
        "здравей" to "здравей ", "хайде" to "хайде ", "мои" to "мои ", "мой" to "мой ", "кои" to "кои ", "кой" to "кой ",
        "твои" to "твои ", "твой" to "твой ", "и" to "и ",
        // й typed as и: the word, not a split ("здраве и", "ха и де") and not the word without the letter
        "здравеи" to "здравей ", "хаиде" to "хайде ", "чакаи" to "чакай ", "слушаи" to "слушай ",
        // и typed as й, also at the start of a capitalised word
        "йскам" to "искам ", "Йскам" to "Искам ",
        // one key next to the right one: the word that is one letter away, not a split into short words ("и свине те", "е ад сам", "на ма ще")
        "исвинете" to "извинете ", "радсам" to "радвам ", "намаше" to "нямаше ",
        // a left-out space between two words still becomes the two words
        "какси" to "как си ", "добресъм" to "добре съм ",
    )
    private val bulgarianBds = listOf("здравеи" to "здравей ", "здравей" to "здравей ", "какси" to "как си ")
    private val english = listOf(
        "hello" to "hello ", "helli" to "hello ", "anx" to "and ", "thw" to "the ", "howare" to "how are ",
    )

    private fun check(label: String, cases: List<Pair<String, String>>, wrong: MutableList<String>) {
        for ((typed, expected) in cases) {
            val got = kit.commit(typed)
            if (got != expected) wrong.add("$label: '$typed' became '$got', expected '$expected'")
        }
    }

    @Test fun `typed words become the intended words after the space, on the device path`() {
        val wrong = ArrayList<String>()
        kit.start("bg")
        check("Bulgarian phonetic", bulgarian, wrong)
        kit.start("bg", "bulgarian_bds")
        check("Bulgarian BDS", bulgarianBds, wrong)
        kit.start("en_US")
        check("English", english, wrong)
        assertEquals(emptyList<String>(), wrong)
    }
}
