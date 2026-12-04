"""D6c and D6d since 2.0.10: a password field never shows the toolbar, so the copy that the audit makes there is made with the Copy key the user pinned to the strip.
The decision function, the reading of the keyboard's keys and the steps that drive the phone, with a fake phone.
Run: python3 -m unittest discover -s tools/leak_audit -p "test_*.py"  (make leak-audit-test)"""
import os
import sys
import types
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import device_checks as dc  # noqa: E402
import device_flow as fl  # noqa: E402
import selftest  # noqa: E402

CANARY = dc.CANARIES["clip_secure"]
PKG = "io.github.nazandrake.taen"


def toolbars(**change):
    rows = [dict(setting=s, focus=f, start=[], expand_found=True, after=[]) for s in ("off", "on") for f in fl.PASSWORD_FOCUSES]
    return [dict(r, **change) if (r["setting"], r["focus"]) == ("on", "webpassword") else r for r in rows]


def good(**change):
    args = dict(control_has_paste=True, off_has_paste=False, on_keys={k: True for k in dc.NUMBER_PASSWORD_KEYS}, toolbars=toolbars(),
                control_toolbar=dict(start=[], expand_found=True, after=["Clipboard"]), pinned_copy_shown=True, copied=CANARY, sensitive=True,
                history=["clip entry"], canary=CANARY, kept_control=True)
    args.update(change)
    return args


class SecureClipboardProblems(unittest.TestCase):
    def test_the_clean_data_have_no_problem(self):
        self.assertEqual(dc.secure_clipboard_problems(**good()), [])

    def test_the_four_password_variations_are_all_looked_at(self):
        self.assertEqual(fl.PASSWORD_FOCUSES, ("password", "numberpassword", "visiblepassword", "webpassword"))
        self.assertEqual({(t["setting"], t["focus"]) for t in toolbars()}, {(s, f) for s in ("off", "on") for f in fl.PASSWORD_FOCUSES})

    def test_toolbar_keys_at_the_start_of_a_password_field(self):
        p = dc.secure_clipboard_problems(**good(toolbars=toolbars(start=["Clipboard", "Undo"])))
        self.assertEqual(p, ["toolbar keys ['Clipboard', 'Undo'] shown in a webpassword field, clipboard keys on when the field started"])

    def test_toolbar_keys_after_the_expand_key_of_a_password_field(self):
        p = dc.secure_clipboard_problems(**good(toolbars=toolbars(after=["Emoji"])))
        self.assertEqual(p, ["toolbar keys ['Emoji'] shown in a webpassword field, clipboard keys on after a tap on its expand key"])

    def test_the_expand_key_missing_in_a_password_field_is_not_a_failure(self):  # nothing to open; the plain field's control proves the check can see the toolbar
        self.assertEqual(dc.secure_clipboard_problems(**good(toolbars=toolbars(expand_found=False))), [])

    def test_no_control_when_the_plain_field_does_not_open_its_toolbar(self):
        for control in (dict(start=[], expand_found=True, after=[]), dict(start=[], expand_found=False, after=["Clipboard"])):
            p = dc.secure_clipboard_problems(**good(control_toolbar=control))
            self.assertEqual(len(p), 1)
            self.assertIn("the check has no positive control", p[0])

    def test_each_key_of_a_number_password_field_with_the_setting_on(self):
        for key in dc.NUMBER_PASSWORD_KEYS:
            keys = {k: k != key for k in dc.NUMBER_PASSWORD_KEYS}
            self.assertEqual(dc.secure_clipboard_problems(**good(on_keys=keys)), ["a number password field has no %r key with the setting on" % key])

    def test_the_pinned_copy_key_has_to_be_on_the_strip(self):
        p = dc.secure_clipboard_problems(**good(pinned_copy_shown=False, copied="old"))
        self.assertIn("the pinned Copy key is not on the strip of the password field with the setting on: the copy could not be made", p)

    def test_the_copy_is_flagged_sensitive_and_not_kept(self):
        self.assertEqual(dc.secure_clipboard_problems(**good(sensitive=False)), ["the copy made in a password field is not flagged sensitive (flag False)"])
        self.assertEqual(dc.secure_clipboard_problems(**good(sensitive=None)), ["the copy made in a password field is not flagged sensitive (flag None)"])
        p = dc.secure_clipboard_problems(**good(history=["clip entry", CANARY]))
        self.assertEqual(len(p), 1)
        self.assertIn("is in the history", p[0])

    def test_the_selftest_plants_each_failure(self):
        rows = selftest.secure_clipboard_checks()
        self.assertEqual(rows[0].status, "PASS", rows[0].summary)
        self.assertNotIn("=False", rows[0].summary)


def node(desc="", text="", cls="ImageButton", pkg=PKG, bounds=(0, 0, 100, 100), clickable=False):
    x1, y1, x2, y2 = bounds
    return {"desc": desc, "text": text, "class": cls, "pkg": pkg, "id": "", "bounds": bounds, "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2, "clickable": clickable, "checked": "",
            "password": False}


class FakePhone:
    """What the keyboard shows (`screen`, a list of nodes), the taps and the helper fields that were opened, in order."""

    def __init__(self, screen=()):
        self.screen = list(screen)
        self.events = []
        self.dev = self
        self.pkg = PKG

    def nodes(self, windows=False):
        return list(self.screen)

    def tap(self, x, y):
        self.events.append(("tap", x, y))

    def sh(self, cmd, timeout=120):
        self.events.append(("sh", cmd))
        return ""

    def field(self, focus="normal", **extras):
        self.events.append(("field", focus, extras))

    def toolbar_open(self):
        self.events.append(("toolbar_open",))

    def read_system_clip_flag(self):
        return CANARY, True

    def type_keys(self, layout, text):
        self.events.append(("type", text))


class KeysOfTheKeyboard(unittest.TestCase):
    def test_the_paste_chip_is_no_key(self):  # found on 2.0.10: a fresh copy shows the chip in a password field, with the setting off too
        chip = node("Paste", "Paste", cls="TextView")
        self.assertIsNone(fl.keyboard_key(FakePhone([chip]), "Paste"))
        key = node("Paste", bounds=(10, 20, 30, 40))
        self.assertEqual(fl.keyboard_key(FakePhone([chip, key]), "Paste")["bounds"], (10, 20, 30, 40))  # positive control: the key is found beside the chip

    def test_a_key_of_the_helper_is_no_key_of_the_keyboard(self):
        self.assertIsNone(fl.keyboard_key(FakePhone([node("Copy", pkg="taen.audit.helper")]), "Copy"))

    def test_the_toolbar_only_keys_are_listed_in_one_order(self):
        phone = FakePhone([node("Undo"), node("Voice input"), node("Select all"), node("Clipboard"), node("Settings", pkg="taen.audit.helper")])
        self.assertEqual(fl.toolbar_keys_shown(phone), ["Clipboard", "Undo"])  # voice and select all are no toolbar-only keys; a helper node is not the keyboard's


class StepsOnThePhone(unittest.TestCase):
    def setUp(self):
        self._sleep = fl.time.sleep
        fl.time.sleep = lambda s: None

    def tearDown(self):
        fl.time.sleep = self._sleep

    def test_a_password_field_starts_after_a_field_that_left_the_toolbar_open_and_is_not_normalized(self):
        phone = FakePhone([node("More keys", bounds=(0, 0, 100, 100))])
        state = fl.expand_state(phone, "webpassword", "on", normalize=False)
        order = [e for e in phone.events if e[0] in ("field", "toolbar_open", "tap")]
        self.assertEqual(order, [("field", "normal", {}), ("toolbar_open",), ("field", "webpassword", {"normalize": False}), ("tap", 50, 50)])
        self.assertEqual(state, {"setting": "on", "focus": "webpassword", "start": [], "expand_found": True, "after": []})

    def test_toolbar_keys_on_the_screen_are_reported_at_both_moments(self):
        phone = FakePhone([node("More keys"), node("Clipboard")])
        self.assertEqual(fl.expand_state(phone, "password")["start"], ["Clipboard"])
        self.assertEqual(fl.expand_state(phone, "password")["after"], ["Clipboard"])

    def test_no_expand_key_is_reported_and_nothing_is_tapped(self):
        phone = FakePhone([])
        self.assertFalse(fl.expand_state(phone, "password")["expand_found"])
        self.assertEqual([e for e in phone.events if e[0] == "tap"], [])

    def test_the_pinned_copy_key_is_tapped_and_the_clip_read(self):
        phone = FakePhone([node("Copy", bounds=(900, 1100, 1000, 1200))])
        self.assertEqual(fl.copy_from_password_field(phone, CANARY), (True, CANARY, True))
        self.assertEqual([e for e in phone.events if e[0] in ("field", "type", "tap")], [("field", "password", {}), ("type", CANARY), ("tap", 950, 1150)])

    def test_without_the_key_nothing_is_tapped_and_the_row_says_so(self):
        phone = FakePhone([])
        self.assertEqual(fl.copy_from_password_field(phone, CANARY)[0], False)
        self.assertEqual([e for e in phone.events if e[0] == "tap"], [])


class PinnedKeysDialog(unittest.TestCase):
    """set_pinned_copy_key on the dialog as it was measured on the reference phone (1080 x 1920): the Copy row is the last one, its switch is the clickable view of the row."""

    def setUp(self):
        self._sleep = fl.time.sleep
        fl.time.sleep = lambda s: None
        self.screen = [node("", "Copy", cls="TextView", bounds=(318, 1686, 816, 1734)),
                       node("", "Select word", cls="TextView", bounds=(318, 1530, 816, 1590)),
                       node("", "", cls="View", bounds=(816, 1644, 972, 1758), clickable=True),  # the switch of the Copy row
                       node("", "", cls="View", bounds=(816, 1488, 972, 1632), clickable=True),  # the switch of the Select word row
                       node("", "OK", cls="TextView", bounds=(856, 1800, 914, 1860)),
                       node("", "Default", cls="TextView", bounds=(630, 1800, 762, 1860))]
        run = types.SimpleNamespace()
        self.dev = FakePhone()
        self.dev.screen = self.screen  # the same list: a swipe changes what the phone shows
        self.dev.texts = lambda: [n["text"] for n in self.screen if n["text"]]
        self.dev.tap_text = lambda text, exact=False, **k: self.dev.events.append(("tap_text", text))
        real_sh = self.dev.sh

        def sh(cmd, timeout=120):  # a swipe in the dialog moves the list rows up by 500 px (the buttons stay)
            real_sh(cmd, timeout)
            if cmd.startswith("input swipe"):
                for i, n in enumerate(self.screen):
                    if n["text"] not in ("OK", "Default"):
                        x1, y1, x2, y2 = n["bounds"]
                        self.screen[i] = dict(n, bounds=(x1, y1 - 500, x2, y2 - 500), cy=n["cy"] - 500)
            return ""
        self.dev.sh = sh
        self.dev.key = lambda k: None
        run.dev = self.dev
        run.settings_home = lambda: self.dev.events.append(("settings_home",))
        run.open_section = lambda name: self.dev.events.append(("open_section", name))
        run.scroll_to = lambda text, **k: self.dev.events.append(("scroll_to", text))
        self.run = run

    def tearDown(self):
        fl.time.sleep = self._sleep

    def test_pinning_taps_the_switch_of_the_copy_row_and_ok(self):
        fl.set_pinned_copy_key(self.run, True)
        taps = [e for e in self.dev.events if e[0] in ("tap", "tap_text")]
        # the Copy row (y 1686-1734 on the first screen) is moved into view by one swipe; its switch, not the neighbour's (cy 1560 - 500), is tapped
        self.assertEqual(taps, [("tap_text", "Select pinned toolbar keys"), ("tap", 894, 1201), ("tap_text", "OK")])
        self.assertIn(("open_section", "Toolbar"), self.dev.events)

    def test_unpinning_takes_the_default_button(self):
        fl.set_pinned_copy_key(self.run, False)
        self.assertEqual([e for e in self.dev.events if e[0] == "tap_text"], [("tap_text", "Select pinned toolbar keys"), ("tap_text", "Default")])
        self.assertEqual([e for e in self.dev.events if e[0] == "tap"], [])

    def test_a_dialog_without_the_copy_row_raises_after_a_bounded_search(self):
        self.screen[:] = [n for n in self.screen if n["text"] != "Copy"]
        with self.assertRaisesRegex(RuntimeError, "Copy key is not in the pinned toolbar keys dialog"):
            fl.set_pinned_copy_key(self.run, True)
        self.assertEqual(len([e for e in self.dev.events if e[0] == "sh"]), 6)  # six swipes, no more


if __name__ == "__main__":
    unittest.main()
